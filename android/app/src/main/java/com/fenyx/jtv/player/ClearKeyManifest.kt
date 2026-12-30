package com.fenyx.jtv.player

import android.util.Pair
import androidx.media3.common.C
import androidx.media3.common.DrmInitData.SchemeData
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.extractor.mp4.PsshAtomUtil
import org.xmlpull.v1.XmlPullParser
import java.util.UUID

/**
 * For channels whose playlist gives the keys: some streams are protected but don't say with which key (no
 * `default_KID`), and the player then takes them for unplayable. They get the ids of the keys we hold, [jwk].
 */
@UnstableApi
class ClearKeyManifestParser(jwk: String) : DashManifestParser() {
    private val pssh = keyIdsOf(jwk).takeIf { it.isNotEmpty() }?.let { PsshAtomUtil.buildPsshAtom(C.COMMON_PSSH_UUID, it.toTypedArray(), null) }

    override fun parseContentProtection(xpp: XmlPullParser): Pair<String?, SchemeData?> {
        val read = super.parseContentProtection(xpp)
        return if (pssh == null || read.first == null || read.second != null) read
        else Pair(read.first, SchemeData(C.COMMON_PSSH_UUID, MimeTypes.VIDEO_MP4, pssh))
    }
}

/** The key ids in a JSON key set (`{"keys":[{"kid":"<base64url>",…}]}`). */
internal fun keyIdsOf(jwk: String): List<UUID> = Regex(""""kid"\s*:\s*"([^"]+)"""").findAll(jwk).mapNotNull { m ->
    com.fenyx.jtv.data.ZeeRepository.normalizeKeyId(m.groupValues[1])
        ?.let { h -> UUID.fromString("${h.take(8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.drop(20)}") }
}.distinct().toList()
