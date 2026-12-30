package com.fenyx.jtv.data

/**
 * The player's picture sizes (0 fit, 3 stretch, 4 zoom, 5 4:3, 6 16:9): the usual one (Settings → Picture
 * size) and the channels that keep their own (#82). Keyed by the shown channel's id, so the language
 * copies of a channel share one size. A null id (no channel) uses and changes the usual size.
 */
data class PictureSizes(val usual: Int = 0, val own: Map<String, Int> = emptyMap()) {

    fun sizeFor(id: String?): Int = own[id] ?: usual

    fun hasOwn(id: String?): Boolean = id in own

    /** [mode] for this channel only. The usual size needs no entry: the channel just follows it again. */
    fun pick(id: String?, mode: Int): PictureSizes = when {
        id == null -> copy(usual = mode)
        normal(mode) == normal(usual) -> reset(id)
        // Taken out first, so the newest choice is last and the cap drops the oldest.
        else -> copy(own = capped((own - id).entries.map { it.key to it.value } + (id to mode)))
    }

    /** The channel follows the usual size again. */
    fun reset(id: String?): PictureSizes = if (id != null && id in own) copy(own = own - id) else this

    /** This channel's size becomes the usual one; other channels with their own size keep it. */
    fun makeUsual(id: String?): PictureSizes = copy(usual = sizeFor(id)).reset(id)

    /** "id:size,id:size", oldest first. */
    fun encodeOwn(): String = own.entries.joinToString(",") { "${it.key}:${it.value}" }

    companion object {
        const val MAX_OWN = 200
        private val SIZES = setOf(0, 3, 4, 5, 6)

        /** Older builds stored stretch and zoom as 1 and 2. */
        fun normal(mode: Int): Int = when (mode) { 1 -> 3; 2 -> 4; else -> mode }

        /** Entries that make no sense (an edited backup) are skipped. */
        fun decode(usual: Int?, own: String?): PictureSizes = PictureSizes(
            usual ?: 0,
            capped(own.orEmpty().split(',').mapNotNull { e ->
                val id = e.substringBeforeLast(':', "").trim()
                val size = e.substringAfterLast(':').trim().toIntOrNull()
                if (id.isEmpty() || size == null || size !in SIZES) null else id to size
            }),
        )

        private fun capped(entries: List<Pair<String, Int>>): Map<String, Int> = entries.takeLast(MAX_OWN).toMap()
    }
}
