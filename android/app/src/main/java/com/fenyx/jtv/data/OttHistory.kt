package com.fenyx.jtv.data

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * "Continue watching" for OTT: where each unfinished video was left, newest first. One file per Jio account, on
 * this device only (never in a backup).
 */
object OttHistory {
    @Immutable
    data class Entry(val item: OttCatalogItem, val positionMs: Long, val durationMs: Long) {
        val progress: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    /** Per-title audio preference and verified Media3 audio tracks (kept across "Start over" and completion). */
    @Immutable
    data class AudioPref(
        val selectedCode: String? = null,
        val learned: List<OttAudioLanguage> = emptyList(),
        val partnerOnly: Boolean = false,
    )

    private const val MAX = 20
    private const val MAX_AUDIO = 200
    private const val MIN_WATCHED_MS = 10_000L
    private const val SAVE_EVERY_MS = 10_000L
    private val UNKNOWN_AUDIO_CODES = setOf("und", "unk", "mul", "zxx")

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val _audio = MutableStateFlow<Map<String, AudioPref>>(emptyMap())
    val audio: StateFlow<Map<String, AudioPref>> = _audio.asStateFlow()

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @Volatile private var file: File? = null
    @Volatile private var audioFile: File? = null
    private var savedAt = 0L

    /** Reads [accountKey]'s list and audio prefs; null (signed out) shows none. */
    fun open(context: Context, accountKey: String?) {
        val hash = accountKey?.hashCode()?.toUInt()?.toString(16)
        val next = hash?.let { File(context.noBackupFilesDir, "ott_history_$it.json") }
        val nextAudio = hash?.let { File(context.noBackupFilesDir, "ott_audio_$it.json") }
        if (next == file && nextAudio == audioFile) return
        file = next
        audioFile = nextAudio
        _entries.value = emptyList()
        _audio.value = emptyMap()
        if (next != null && nextAudio != null) io.launch {
            val old = runCatching { parse(next.readText()) }.getOrDefault(emptyList())
            val oldAudio = runCatching { parseAudio(nextAudio.readText()) }.getOrDefault(emptyMap())
            if (file == next) _entries.update { it.ifEmpty { old } }
            if (audioFile == nextAudio) _audio.update { current -> if (current.isEmpty()) oldAudio else oldAudio + current }
        }
    }

    internal fun audioKey(item: OttCatalogItem): String =
        "${item.providerId.lowercase()}:${(item.contentId ?: item.id).lowercase()}"

    /** Prioritizes discovered Media3 tracks over explicit catalogue metadata; empty for partner-app titles. */
    internal fun resolveAudioLanguages(
        item: OttCatalogItem,
        learned: List<OttAudioLanguage>,
        partnerOnly: Boolean,
    ): List<OttAudioLanguage> {
        if (partnerOnly) return emptyList()
        if (learned.isNotEmpty()) return deduplicateLanguages(learned)
        return deduplicateLanguages(item.audioLanguages)
    }

    private fun deduplicateLanguages(langs: List<OttAudioLanguage>): List<OttAudioLanguage> {
        val byCode = linkedMapOf<String, OttAudioLanguage>()
        for (l in langs) {
            val norm = OttRepository.normalizeOttLanguage(l.code) ?: continue
            if (norm.first in UNKNOWN_AUDIO_CODES) continue
            val existing = byCode[norm.first]
            if (existing == null) byCode[norm.first] = l.copy(code = norm.first, label = norm.second)
            else byCode[norm.first] = existing.copy(isOriginal = existing.isOriginal || l.isOriginal, trackCount = existing.trackCount + l.trackCount)
        }
        return byCode.values.toList()
    }

    /** Returns the active language code when multiple choices exist, falling back cleanly if saved code is unavailable. */
    internal fun effectiveAudioSelection(choices: List<OttAudioLanguage>, savedCode: String?): String? {
        if (choices.size < 2) return null
        val normSaved = savedCode?.let { OttRepository.normalizeOttLanguage(it)?.first }
        if (normSaved != null && choices.any { it.code.equals(normSaved, ignoreCase = true) }) return normSaved
        return choices.firstOrNull { it.isOriginal }?.code ?: choices.first().code
    }

    internal enum class AudioDisplayMode { Hidden, MultiSelect, SingleReadOnly, SingleWithHint }

    internal fun audioDisplayMode(
        choicesCount: Int,
        hasVerifiedLearned: Boolean,
        partnerOnly: Boolean,
        hasPrimaryLanguage: Boolean,
    ): AudioDisplayMode = when {
        !partnerOnly && choicesCount >= 2 -> AudioDisplayMode.MultiSelect
        hasPrimaryLanguage || choicesCount == 1 ->
            if (hasVerifiedLearned || partnerOnly) AudioDisplayMode.SingleReadOnly
            else AudioDisplayMode.SingleWithHint
        else -> AudioDisplayMode.Hidden
    }

    internal fun preferredAudio(item: OttCatalogItem, pref: AudioPref?, defaultCode: String): String {
        if (pref?.partnerOnly == true) return defaultCode
        val code = pref?.selectedCode ?: defaultCode
        val choices = resolveAudioLanguages(item, pref?.learned.orEmpty(), false)
        return effectiveAudioSelection(choices, code) ?: code
    }

    fun selectedAudioOf(item: OttCatalogItem): String? =
        _audio.value[audioKey(item)]?.takeIf { !it.partnerOnly }?.selectedCode

    fun selectAudio(item: OttCatalogItem, rawCode: String?) {
        val key = audioKey(item)
        val norm = rawCode?.let { OttRepository.normalizeOttLanguage(it)?.first }
            ?.takeIf { it !in UNKNOWN_AUDIO_CODES } ?: return
        var changed = false
        _audio.update { map ->
            val prev = map[key]
            if (prev?.partnerOnly == true || prev?.selectedCode == norm) return@update map
            changed = true
            boundedPut(map, key, (prev ?: AudioPref()).copy(selectedCode = norm))
        }
        if (changed) saveAudio()
    }

    fun recordLearnedAudio(item: OttCatalogItem, rawCodes: List<String>) {
        val filtered = rawCodes.mapNotNull { c ->
            val norm = OttRepository.normalizeOttLanguage(c)?.first ?: return@mapNotNull null
            norm.takeIf { it !in UNKNOWN_AUDIO_CODES }
        }
        if (filtered.isEmpty()) return
        val learned = OttRepository.normalizeMedia3AudioLanguages(filtered)
        if (learned.isEmpty()) return
        val key = audioKey(item)
        var changed = false
        _audio.update { map ->
            val prev = map[key]
            if (prev?.partnerOnly == true || prev?.learned == learned) return@update map
            changed = true
            boundedPut(map, key, (prev ?: AudioPref()).copy(learned = learned))
        }
        if (changed) saveAudio()
    }

    /** Marks a title requiring external partner-app playback so no JTV audio selector/prefs are used. */
    fun markPartnerOnly(item: OttCatalogItem) {
        val key = audioKey(item)
        var changed = false
        _audio.update { map ->
            val prev = map[key]
            if (prev?.partnerOnly == true && prev.selectedCode == null && prev.learned.isEmpty()) return@update map
            changed = true
            boundedPut(map, key, AudioPref(partnerOnly = true))
        }
        if (changed) saveAudio()
    }

    private fun boundedPut(map: Map<String, AudioPref>, key: String, value: AudioPref): Map<String, AudioPref> {
        val next = LinkedHashMap<String, AudioPref>(map.size + 1)
        map.forEach { (k, v) -> if (k != key) next[k] = v }
        next[key] = value
        while (next.size > MAX_AUDIO) next.remove(next.keys.first())
        return next
    }

    fun positionOf(item: OttCatalogItem): Long? = _entries.value.firstOrNull { it.item.isSame(item) }?.positionMs

    fun record(item: OttCatalogItem, positionMs: Long, durationMs: Long) {
        _entries.update { after(it, item, positionMs, durationMs) }
        val now = System.currentTimeMillis()
        if (now - savedAt >= SAVE_EVERY_MS) { savedAt = now; save() }
    }

    fun forget(item: OttCatalogItem) { _entries.update { l -> l.filterNot { it.item.isSame(item) } }; save() }

    fun clear() { _entries.value = emptyList(); save() }

    fun save() {
        val f = file ?: return
        val list = _entries.value
        io.launch { runCatching { val tmp = File(f.path + ".tmp"); tmp.writeText(json(list)); tmp.renameTo(f) } }
    }

    private fun saveAudio() {
        val f = audioFile ?: return
        val snapshot = _audio.value
        io.launch { runCatching { val tmp = File(f.path + ".tmp"); tmp.writeText(audioJson(snapshot)); tmp.renameTo(f) } }
    }

    /** Test/account-reset helper: replaces in-memory audio prefs without touching disk. */
    internal fun resetAudioForTest(prefs: Map<String, AudioPref> = emptyMap()) {
        file = null
        audioFile = null
        _audio.value = prefs
    }

    internal fun audioJson(map: Map<String, AudioPref>): String {
        val root = JSONObject()
        map.forEach { (k, p) ->
            val arr = JSONArray(p.learned.map { l ->
                JSONObject().put("code", l.code).put("label", l.label).put("orig", l.isOriginal).put("count", l.trackCount)
            })
            root.put(k, JSONObject().putOpt("sel", p.selectedCode).put("partner", p.partnerOnly).put("langs", arr))
        }
        return root.toString()
    }

    internal fun parseAudio(text: String): Map<String, AudioPref> {
        val root = JSONObject(text)
        val out = LinkedHashMap<String, AudioPref>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val o = root.optJSONObject(k) ?: continue
            val sel = o.optString("sel").takeIf { it.isNotEmpty() }
            val partner = o.optBoolean("partner", false)
            val arr = o.optJSONArray("langs")
            val langs = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                val lo = arr.optJSONObject(i) ?: return@mapNotNull null
                val code = lo.optString("code").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val label = lo.optString("label").takeIf { it.isNotEmpty() } ?: code
                OttAudioLanguage(code, label, lo.optBoolean("orig", false), lo.optInt("count", 1))
            }
            out[k] = AudioPref(if (partner) null else sel, if (partner) emptyList() else langs, partner)
        }
        return out
    }

    private fun OttCatalogItem.isSame(o: OttCatalogItem) = id == o.id && providerId.equals(o.providerId, ignoreCase = true)

    /** [list] once [item] was watched up to [positionMs]: a few seconds don't count, and a finished one leaves. */
    internal fun after(list: List<Entry>, item: OttCatalogItem, positionMs: Long, durationMs: Long): List<Entry> {
        if (durationMs <= 0L || positionMs < MIN_WATCHED_MS) return list
        val rest = list.filterNot { it.item.isSame(item) }
        if (positionMs >= durationMs * 95 / 100) return rest
        return (listOf(Entry(item, positionMs, durationMs)) + rest).take(MAX)
    }

    private fun json(list: List<Entry>) = JSONArray(list.map { e ->
        val i = e.item
        JSONObject().put("id", i.id).put("title", i.title).putOpt("subtitle", i.subtitle).putOpt("description", i.description).putOpt("image", i.imageUrl)
            .putOpt("wide", i.landscapeImageUrl).put("stream", i.streamType.wireValue).put("provider", i.providerId).putOpt("channel", i.channelId)
            .putOpt("content", i.contentId).putOpt("sub", i.subCategoryId).putOpt("type", i.contentType).putOpt("length", i.durationText)
            .put("pos", e.positionMs).put("dur", e.durationMs)
    }).toString()

    private fun parse(text: String): List<Entry> = JSONArray(text).let { a ->
        (0 until a.length()).mapNotNull { n ->
            val o = a.optJSONObject(n) ?: return@mapNotNull null
            fun s(k: String) = o.optString(k).takeIf { it.isNotEmpty() }
            Entry(
                OttCatalogItem(
                    id = s("id") ?: return@mapNotNull null, title = s("title") ?: return@mapNotNull null, subtitle = s("subtitle"), description = s("description"),
                    imageUrl = s("image"), streamType = OttStreamType.entries.firstOrNull { it.wireValue == s("stream") } ?: return@mapNotNull null,
                    providerId = s("provider") ?: return@mapNotNull null, channelId = s("channel"), contentId = s("content"), subCategoryId = s("sub"),
                    landscapeImageUrl = s("wide"), contentType = s("type"), durationText = s("length"),
                ),
                o.optLong("pos"), o.optLong("dur"),
            )
        }
    }
}
