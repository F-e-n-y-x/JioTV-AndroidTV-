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

    private const val MAX = 20
    private const val MIN_WATCHED_MS = 10_000L
    private const val SAVE_EVERY_MS = 10_000L

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @Volatile private var file: File? = null
    private var savedAt = 0L

    /** Reads [accountKey]'s list; null (signed out) shows none. */
    fun open(context: Context, accountKey: String?) {
        val next = accountKey?.let { File(context.noBackupFilesDir, "ott_history_${it.hashCode().toUInt().toString(16)}.json") }
        if (next == file) return
        file = next
        _entries.value = emptyList()
        if (next != null) io.launch { val old = runCatching { parse(next.readText()) }.getOrDefault(emptyList()); if (file == next) _entries.update { it.ifEmpty { old } } }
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
