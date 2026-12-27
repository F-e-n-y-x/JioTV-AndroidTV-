package com.fenyx.jtv.ui.stage

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.fenyx.jtv.theme.Jtv
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The page colour behind a show: its picture's own hue, muted and dark (light theme: pale) enough that
 * text always reads. [pixels] are ARGB; colourful pixels count for more, so a grey sky doesn't win over
 * the red costume in front of it. Null when the picture has no real colour.
 */
internal fun tintOf(pixels: IntArray, dark: Boolean): Int? {
    var r = 0.0; var g = 0.0; var b = 0.0; var total = 0.0
    for (p in pixels) {
        val pr = (p shr 16 and 0xFF) / 255.0; val pg = (p shr 8 and 0xFF) / 255.0; val pb = (p and 0xFF) / 255.0
        val hi = max(pr, max(pg, pb)); val lo = min(pr, min(pg, pb))
        val w = (hi - lo) * hi + 0.02
        r += pr * w; g += pg * w; b += pb * w; total += w
    }
    if (total == 0.0) return null
    r /= total; g /= total; b /= total
    val hi = max(r, max(g, b)); val lo = min(r, min(g, b)); val d = hi - lo
    if (d < 0.03) return null
    val l0 = (hi + lo) / 2
    val s0 = d / (1 - abs(2 * l0 - 1)).coerceAtLeast(0.01)
    val h = 60 * when (hi) {
        r -> ((g - b) / d + 6) % 6
        g -> (b - r) / d + 2
        else -> (r - g) / d + 4
    }
    return hsl(h, min(s0, if (dark) 0.42 else 0.35), if (dark) 0.115 else 0.92)
}

private fun hsl(h: Double, s: Double, l: Double): Int {
    val c = (1 - abs(2 * l - 1)) * s
    val x = c * (1 - abs(h / 60 % 2 - 1))
    val m = l - c / 2
    val (r, g, b) = when ((h / 60).toInt()) {
        0 -> Triple(c, x, 0.0); 1 -> Triple(x, c, 0.0); 2 -> Triple(0.0, c, x)
        3 -> Triple(0.0, x, c); 4 -> Triple(x, 0.0, c); else -> Triple(c, 0.0, x)
    }
    fun ch(v: Double) = ((v + m) * 255).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
}

/** Picture url + theme → its tint (0 = no colour in it). */
private val tints = LruCache<String, Int>(200)

private suspend fun loadTint(ctx: Context, url: String, dark: Boolean): Int? {
    val key = "$dark:$url"
    tints.get(key)?.let { return it.takeIf { t -> t != 0 } }
    // Same decode as the channel card, so this is normally just a disk-cache read; software bitmap to read pixels.
    val req = coil.request.ImageRequest.Builder(ctx).data(url).size(48, 27).allowHardware(false).allowRgb565(true).build()
    val src = (coil.Coil.imageLoader(ctx).execute(req).drawable as? BitmapDrawable)?.bitmap ?: return null
    val bmp = android.graphics.Bitmap.createScaledBitmap(src, 32, 18, true)
    val px = IntArray(32 * 18)
    bmp.getPixels(px, 0, 32, 0, 0, 32, 18)
    val t = tintOf(px, dark)
    tints.put(key, t ?: 0)
    return t
}

/** Which show's picture gave the page its colour last (home and guide set it, the other pages follow it). */
internal object StageGround { var lastPicture by mutableStateOf<String?>(null) }

/** The page colour for [url], faded from the previous one. Read it while drawing, so a fade recomposes nothing. */
@Composable
internal fun rememberShowTint(url: String?, colors: com.fenyx.jtv.theme.JtvColors = Jtv.colors): State<Color> {
    val ctx = LocalContext.current
    val dark = colors.isDark
    val plain = colors.bg
    // Known already: start there, so a page opened later has its colour from the first frame.
    var target by remember(dark) { mutableStateOf(url?.let { tints.get("$dark:$it") }?.takeIf { it != 0 }?.let { Color(it) } ?: plain) }
    LaunchedEffect(url, dark) { target = url?.let { loadTint(ctx, it, dark) }?.let { Color(it) } ?: plain }
    return animateColorAsState(target, tween(280), label = "show tint")
}
