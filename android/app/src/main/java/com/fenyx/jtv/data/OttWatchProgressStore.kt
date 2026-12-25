package com.fenyx.jtv.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.MessageDigest

/**
 * Local-only, account-scoped persistent watch progress for seekable OTT VOD content.
 * Never persists tokens, cookies, signed playback URLs, license URLs, or DRM payloads.
 */
data class OttWatchProgressEntry(
    val providerId: String,
    val contentId: String? = null,
    val itemId: String,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val imageUrl: String? = null,
    val streamType: String = OttStreamType.VOD.wireValue,
    val channelId: String? = null,
    val subCategoryId: String? = null,
    val contentType: String? = null,
    val seriesId: String? = null,
    val seasonId: String? = null,
    val episodeId: String? = null,
    val positionMs: Long,
    val durationMs: Long = 0L,
    val lastWatchedAtMs: Long,
    val selectedAudioLanguage: String? = null,
    val completed: Boolean = false,
    val writeSeq: Long = 0L,
) {
    val compositeKey: String
        get() = OttWatchProgressStore.compositeKey(providerId, contentId, itemId)

    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    val remainingMs: Long
        get() = if (durationMs > 0L) (durationMs - positionMs).coerceAtLeast(0L) else 0L

    fun toCatalogItem(): OttCatalogItem = OttCatalogItem(
        id = itemId,
        title = title,
        subtitle = subtitle,
        description = description,
        imageUrl = imageUrl,
        streamType = OttStreamType.entries.firstOrNull { it.wireValue == streamType } ?: OttStreamType.VOD,
        providerId = providerId,
        channelId = channelId,
        contentId = contentId,
        subCategoryId = subCategoryId,
        contentType = contentType,
    )
}

class OttWatchProgressStore(
    private val baseDir: File,
    private val nowMs: () -> Long = { JioClock.nowMs() },
) {
    private val lock = Any()
    private val _entries = MutableStateFlow<List<OttWatchProgressEntry>>(emptyList())
    val entries: StateFlow<List<OttWatchProgressEntry>> = _entries.asStateFlow()

    @Volatile
    private var activeAccountKey: String? = null
    private var accountGeneration: Long = 0L
    private var seqCounter: Long = 0L
    private val cache = linkedMapOf<String, OttWatchProgressEntry>()
    private val learnedLangs = linkedMapOf<String, Pair<Long, List<OttAudioLanguage>>>()
    private var loadedAccountKey: String? = null

    fun setActiveAccount(rawAccountId: String?): Long = synchronized(lock) {
        val key = rawAccountId?.takeIf { it.isNotBlank() }?.let(::hashAccount)
        if (key == activeAccountKey && loadedAccountKey == key) return accountGeneration
        activeAccountKey = key
        accountGeneration++
        cache.clear()
        learnedLangs.clear()
        loadedAccountKey = key
        if (key != null) {
            loadFromDisk(key).forEach { entry ->
                cache[entry.compositeKey] = entry
                if (entry.writeSeq > seqCounter) seqCounter = entry.writeSeq
            }
            loadLearnedLangsLocked(key)
        }
        publishLocked()
        return accountGeneration
    }

    fun currentGeneration(): Long = synchronized(lock) { accountGeneration }

    fun clearActiveAccountMemory() = synchronized(lock) {
        activeAccountKey = null
        loadedAccountKey = null
        accountGeneration++
        cache.clear()
        learnedLangs.clear()
        publishLocked()
    }

    fun nextWriteSeq(): Long = synchronized(lock) { ++seqCounter }

    fun save(
        item: OttCatalogItem,
        positionMs: Long,
        durationMs: Long,
        isSeekable: Boolean,
        completed: Boolean = false,
        selectedAudioLanguage: String? = null,
        seriesId: String? = null,
        seasonId: String? = null,
        episodeId: String? = null,
        expectedGeneration: Long? = null,
        writeSeq: Long? = null,
        forceReset: Boolean = false,
    ): Boolean {
        if (!isSeekable && !completed && !forceReset) return false
        // Only reject unsupported items; provider-backed OTT movies often report streamType=provider
        // while being finite-duration seekable VOD in Media3.
        if (item.streamType == OttStreamType.UNSUPPORTED && !completed && !forceReset) return false
        synchronized(lock) {
            val acc = activeAccountKey ?: return false
            if (expectedGeneration != null && expectedGeneration != accountGeneration) return false
            val key = compositeKey(item.providerId, item.contentId, item.id)
            val existing = cache[key]
            val effectiveSeq = writeSeq ?: ++seqCounter
            if (existing != null && effectiveSeq < existing.writeSeq) return false
            if (effectiveSeq > seqCounter) seqCounter = effectiveSeq

            val safeDuration = durationMs.coerceAtLeast(0L)
            val safePos = if (positionMs < 0L) 0L else positionMs
            val isCompleted = completed || isCompletedProgress(safePos, safeDuration)

            if (forceReset) {
                if (selectedAudioLanguage.isNullOrBlank() && existing?.selectedAudioLanguage.isNullOrBlank()) {
                    cache.remove(key)
                } else {
                    cache[key] = (existing ?: OttWatchProgressEntry(
                        providerId = item.providerId,
                        contentId = item.contentId,
                        itemId = item.id,
                        title = item.title,
                        subtitle = item.subtitle,
                        description = item.description,
                        imageUrl = item.imageUrl,
                        streamType = item.streamType.wireValue,
                        channelId = item.channelId,
                        subCategoryId = item.subCategoryId,
                        contentType = item.contentType,
                        seriesId = seriesId,
                        seasonId = seasonId,
                        episodeId = episodeId,
                        positionMs = 0L,
                        durationMs = safeDuration,
                        lastWatchedAtMs = nowMs(),
                        selectedAudioLanguage = selectedAudioLanguage,
                        completed = false,
                        writeSeq = effectiveSeq,
                    )).copy(
                        positionMs = 0L,
                        durationMs = safeDuration.takeIf { it > 0L } ?: existing?.durationMs ?: 0L,
                        completed = false,
                        lastWatchedAtMs = nowMs(),
                        selectedAudioLanguage = selectedAudioLanguage ?: existing?.selectedAudioLanguage,
                        writeSeq = effectiveSeq,
                    )
                }
            } else {
                // Ignore transient zero/invalid positions unless explicitly resetting.
                if (safePos <= 0L && !isCompleted) return false
                // Preserve existing audio language when caller does not specify a new one.
                val lang = selectedAudioLanguage?.takeIf { it.isNotBlank() } ?: existing?.selectedAudioLanguage
                cache[key] = OttWatchProgressEntry(
                    providerId = item.providerId,
                    contentId = item.contentId,
                    itemId = item.id,
                    title = item.title,
                    subtitle = item.subtitle,
                    description = item.description,
                    imageUrl = item.imageUrl,
                    streamType = item.streamType.wireValue,
                    channelId = item.channelId,
                    subCategoryId = item.subCategoryId,
                    contentType = item.contentType,
                    seriesId = seriesId ?: existing?.seriesId,
                    seasonId = seasonId ?: existing?.seasonId,
                    episodeId = episodeId ?: existing?.episodeId,
                    positionMs = if (isCompleted && safeDuration > 0L) safeDuration else safePos,
                    durationMs = safeDuration.takeIf { it > 0L } ?: existing?.durationMs ?: 0L,
                    lastWatchedAtMs = nowMs(),
                    selectedAudioLanguage = lang,
                    completed = isCompleted,
                    writeSeq = effectiveSeq,
                )
            }
            evictOverflowLocked()
            writeToDisk(acc, cache.values.toList())
            publishLocked()
            return true
        }
    }

    fun getEntry(item: OttCatalogItem): OttWatchProgressEntry? = synchronized(lock) {
        cache[compositeKey(item.providerId, item.contentId, item.id)]
    }

    fun getEntryByKey(key: String): OttWatchProgressEntry? = synchronized(lock) { cache[key] }

    fun getResumePositionMs(item: OttCatalogItem, resolvedDurationMs: Long = 0L): Long {
        val entry = getEntry(item) ?: return -1L
        if (!isEligibleForContinueWatching(entry)) return -1L
        return validateResumePosition(entry.positionMs, resolvedDurationMs.takeIf { it > 0L } ?: entry.durationMs)
    }

    fun getSavedAudioLanguage(item: OttCatalogItem): String? = getEntry(item)?.selectedAudioLanguage

    fun recordLearnedLanguages(
        item: OttCatalogItem,
        languages: List<OttAudioLanguage>,
        expectedGeneration: Long? = null,
    ): Boolean {
        if (languages.isEmpty()) return false
        synchronized(lock) {
            val acc = activeAccountKey ?: return false
            if (expectedGeneration != null && expectedGeneration != accountGeneration) return false
            val key = compositeKey(item.providerId, item.contentId, item.id)
            learnedLangs[key] = nowMs() to languages
            if (learnedLangs.size > MAX_LEARNED_LANG_ENTRIES) {
                val keep = learnedLangs.entries.sortedByDescending { it.value.first }.take(MAX_LEARNED_LANG_ENTRIES)
                learnedLangs.clear()
                keep.forEach { learnedLangs[it.key] = it.value }
            }
            writeLearnedLangsLocked(acc)
            return true
        }
    }

    fun getLearnedLanguages(item: OttCatalogItem): List<OttAudioLanguage> = synchronized(lock) {
        val key = compositeKey(item.providerId, item.contentId, item.id)
        val entry = learnedLangs[key] ?: return emptyList()
        if (nowMs() - entry.first > LEARNED_LANG_TTL_MS) {
            learnedLangs.remove(key)
            return emptyList()
        }
        return entry.second
    }

    fun continueWatchingEntries(): List<OttWatchProgressEntry> = synchronized(lock) {
        buildContinueWatchingList(cache.values.toList())
    }

    fun remove(compositeKey: String): Boolean = synchronized(lock) {
        val acc = activeAccountKey ?: return false
        val removed = cache.remove(compositeKey) != null
        if (removed) {
            writeToDisk(acc, cache.values.toList())
            publishLocked()
        }
        return removed
    }

    fun clearCurrentAccount() {
        synchronized(lock) {
            val acc = activeAccountKey ?: return
            cache.clear()
            learnedLangs.clear()
            accountGeneration++
            fileFor(acc).delete()
            langFileFor(acc).delete()
            publishLocked()
        }
    }

    private fun evictOverflowLocked() {
        if (cache.size <= MAX_ENTRIES_PER_ACCOUNT) return
        val keep = cache.values
            .sortedByDescending { it.lastWatchedAtMs }
            .take(MAX_ENTRIES_PER_ACCOUNT)
        cache.clear()
        keep.forEach { cache[it.compositeKey] = it }
    }

    private fun publishLocked() {
        _entries.value = buildContinueWatchingList(cache.values.toList())
    }

    private fun fileFor(accountHash: String): File = File(baseDir, "$accountHash.json")

    private fun langFileFor(accountHash: String): File = File(baseDir, "${accountHash}_langs.tsv")

    private fun loadLearnedLangsLocked(accountHash: String) {
        val f = langFileFor(accountHash)
        if (!f.exists()) return
        val now = nowMs()
        runCatching {
            f.readText(Charsets.UTF_8).lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                val p = line.split('\t')
                if (p.size < 3) return@forEach
                val key = unesc(p[0]) ?: return@forEach
                val ts = p[1].toLongOrNull() ?: return@forEach
                if (now - ts > LEARNED_LANG_TTL_MS) return@forEach
                val langs = p[2].split(';').mapNotNull { tok ->
                    val flds = tok.split(':')
                    if (flds.size < 4) return@mapNotNull null
                    OttAudioLanguage(
                        code = flds[0],
                        label = flds[1],
                        isOriginal = flds[2] == "1",
                        trackCount = flds[3].toIntOrNull()?.coerceAtLeast(1) ?: 1,
                    )
                }
                if (langs.isNotEmpty()) learnedLangs[key] = ts to langs
            }
        }
    }

    private fun writeLearnedLangsLocked(accountHash: String) {
        runCatching {
            if (!baseDir.exists()) baseDir.mkdirs()
            val target = langFileFor(accountHash)
            val tmp = File(baseDir, "${accountHash}_langs.tmp")
            val body = buildString {
                for ((key, pair) in learnedLangs) {
                    val encoded = pair.second.joinToString(";") { l ->
                        "${l.code.replace(':', ' ').replace(';', ' ')}:" +
                            "${l.label.replace(':', ' ').replace(';', ' ')}:" +
                            "${if (l.isOriginal) '1' else '0'}:${l.trackCount}"
                    }
                    append(esc(key)).append('\t').append(pair.first).append('\t').append(encoded).append('\n')
                }
            }
            tmp.writeText(body, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun loadFromDisk(accountHash: String): List<OttWatchProgressEntry> {
        val f = fileFor(accountHash)
        if (!f.exists()) return emptyList()
        return runCatching {
            decodeEntries(f.readText(Charsets.UTF_8))
        }.getOrElse { emptyList() }
    }

    private fun writeToDisk(accountHash: String, items: List<OttWatchProgressEntry>) {
        runCatching {
            if (!baseDir.exists()) baseDir.mkdirs()
            val target = fileFor(accountHash)
            val tmp = File(baseDir, "$accountHash.tmp")
            tmp.writeText(encodeEntries(items), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    companion object {
        const val MIN_PROGRESS_MS = 30_000L
        const val COMPLETE_RATIO = 0.95
        const val MAX_ENTRIES_PER_ACCOUNT = 100
        const val MAX_LEARNED_LANG_ENTRIES = 200
        const val LEARNED_LANG_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        const val SAVE_INTERVAL_MS = 10_000L

        @Volatile
        private var sharedInstance: OttWatchProgressStore? = null

        fun get(context: Context): OttWatchProgressStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: OttWatchProgressStore(
                    File(context.applicationContext.filesDir, "ott_watch_progress")
                ).also { sharedInstance = it }
            }

        fun compositeKey(providerId: String, contentId: String?, itemId: String): String =
            "${providerId.trim()}\u0000${contentId.orEmpty().trim()}\u0000${itemId.trim()}"

        fun minThresholdMs(durationMs: Long): Long =
            if (durationMs in 1L..299_999L) (durationMs / 10L).coerceAtLeast(1_000L) else MIN_PROGRESS_MS

        fun isCompletedProgress(positionMs: Long, durationMs: Long): Boolean =
            durationMs > 0L && positionMs >= (durationMs * COMPLETE_RATIO).toLong()

        fun isEligibleForContinueWatching(entry: OttWatchProgressEntry): Boolean =
            !entry.completed &&
                entry.positionMs >= minThresholdMs(entry.durationMs) &&
                !isCompletedProgress(entry.positionMs, entry.durationMs)

        fun validateResumePosition(storedPosMs: Long, resolvedDurationMs: Long): Long {
            if (storedPosMs <= 0L) return -1L
            if (resolvedDurationMs > 0L && isCompletedProgress(storedPosMs, resolvedDurationMs)) return -1L
            return storedPosMs
        }

        fun buildContinueWatchingList(all: List<OttWatchProgressEntry>): List<OttWatchProgressEntry> {
            val eligible = all.filter(::isEligibleForContinueWatching)
                .sortedByDescending { it.lastWatchedAtMs }
            val seenSeries = hashSetOf<String>()
            val out = mutableListOf<OttWatchProgressEntry>()
            for (entry in eligible) {
                val sKey = entry.seriesId?.takeIf { it.isNotBlank() }?.let { "${entry.providerId}\u0000$it" }
                if (sKey != null && !seenSeries.add(sKey)) continue
                out.add(entry)
            }
            return out
        }

        fun formatResumeTimestamp(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return String.format(java.util.Locale.US, "%02d:%02d:%02d", h, m, s)
        }

        fun formatDurationShort(ms: Long): String {
            val totalMin = (ms / 60_000L).coerceAtLeast(1L)
            val h = totalMin / 60L
            val m = totalMin % 60L
            return if (h > 0L) "${h}h ${m}m" else "${m}m"
        }

        fun hashAccount(raw: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return bytes.take(12).joinToString("") { "%02x".format(it) }
        }

        // Minimal line-delimited escaping format (zero external deps, pure JVM testable).
        private fun esc(s: String?): String =
            if (s == null) "\\N" else s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

        private fun unesc(s: String): String? {
            if (s == "\\N") return null
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                if (ch == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) {
                        '\\' -> sb.append('\\')
                        't' -> sb.append('\t')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        else -> sb.append(s[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }

        internal fun encodeEntries(items: List<OttWatchProgressEntry>): String =
            buildString {
                for (e in items) {
                    append(esc(e.providerId)).append('\t')
                    append(esc(e.contentId)).append('\t')
                    append(esc(e.itemId)).append('\t')
                    append(esc(e.title)).append('\t')
                    append(esc(e.subtitle)).append('\t')
                    append(esc(e.description)).append('\t')
                    append(esc(e.imageUrl)).append('\t')
                    append(esc(e.streamType)).append('\t')
                    append(esc(e.channelId)).append('\t')
                    append(esc(e.subCategoryId)).append('\t')
                    append(esc(e.contentType)).append('\t')
                    append(esc(e.seriesId)).append('\t')
                    append(esc(e.seasonId)).append('\t')
                    append(esc(e.episodeId)).append('\t')
                    append(e.positionMs).append('\t')
                    append(e.durationMs).append('\t')
                    append(e.lastWatchedAtMs).append('\t')
                    append(esc(e.selectedAudioLanguage)).append('\t')
                    append(if (e.completed) '1' else '0').append('\t')
                    append(e.writeSeq).append('\n')
                }
            }

        internal fun decodeEntries(text: String): List<OttWatchProgressEntry> =
            text.lineSequence().mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val p = line.split('\t')
                if (p.size < 20) return@mapNotNull null
                OttWatchProgressEntry(
                    providerId = unesc(p[0]) ?: return@mapNotNull null,
                    contentId = unesc(p[1]),
                    itemId = unesc(p[2]) ?: return@mapNotNull null,
                    title = unesc(p[3]) ?: return@mapNotNull null,
                    subtitle = unesc(p[4]),
                    description = unesc(p[5]),
                    imageUrl = unesc(p[6]),
                    streamType = unesc(p[7]) ?: OttStreamType.VOD.wireValue,
                    channelId = unesc(p[8]),
                    subCategoryId = unesc(p[9]),
                    contentType = unesc(p[10]),
                    seriesId = unesc(p[11]),
                    seasonId = unesc(p[12]),
                    episodeId = unesc(p[13]),
                    positionMs = p[14].toLongOrNull() ?: return@mapNotNull null,
                    durationMs = p[15].toLongOrNull() ?: 0L,
                    lastWatchedAtMs = p[16].toLongOrNull() ?: 0L,
                    selectedAudioLanguage = unesc(p[17]),
                    completed = p[18] == "1",
                    writeSeq = p[19].toLongOrNull() ?: 0L,
                )
            }.toList()
    }
}
