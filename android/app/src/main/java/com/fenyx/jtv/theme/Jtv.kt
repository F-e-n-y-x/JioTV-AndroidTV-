package com.fenyx.jtv.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.fenyx.jtv.R

/**
 * Colour tokens. The page ([bg]) is black, or white in the light theme, on every screen; panels, sheets and bars
 * lying on it are [panel]. Fills ([s1], [s2], [line]) and quieter text ([t2], [t3]) are see-through steps of [tx].
 */
@Immutable
data class JtvColors(
    val isDark: Boolean,
    val bg: Color,
    val panel: Color,
    val s1: Color,
    val s2: Color,
    val line: Color,
    val tx: Color,
    val t2: Color,
    val t3: Color,
    val inv: Color,
    val invTx: Color,
    val acc: Color,
    val accTx: Color,
    val plate: Color,
    val error: Color,
)

val JtvDark = JtvColors(
    isDark = true,
    bg = Color(0xFF000000), panel = Color(0xFF161616), s1 = Color(0x1AF2F2F2), s2 = Color(0x2EF2F2F2), line = Color(0x2EF2F2F2),
    tx = Color(0xFFF2F2F2), t2 = Color(0xBDF2F2F2), t3 = Color(0x99F2F2F2),
    inv = Color(0xFFF2F2F2), invTx = Color(0xFF000000),
    acc = Color(0xFFF5F5F7), accTx = Color(0xFF141414), plate = Color(0xFF202024), error = Color(0xFFF2726B),
)

val JtvLight = JtvColors(
    isDark = false,
    bg = Color(0xFFFFFFFF), panel = Color(0xFFF3F3F3), s1 = Color(0x0F141416), s2 = Color(0x1C141416), line = Color(0x26141416),
    tx = Color(0xFF141416), t2 = Color(0xC7141416), t3 = Color(0xA8141416),
    inv = Color(0xFF141416), invTx = Color(0xFFFFFFFF),
    acc = Color(0xFF141416), accTx = Color(0xFFFFFFFF), plate = Color(0xFF1B1B1F), error = Color(0xFFC4332B),
)

/** Accent choices: (key, label string resource, dark-theme colour, light-theme colour). Light values are deeper for contrast. */
val ACCENTS = listOf(
    // Stage's own look: colour comes from the show, so the default accent is neutral.
    Triple("white", R.string.accent_white, Color(0xFFF5F5F7) to Color(0xFF141416)),
    Triple("amber", R.string.accent_amber, Color(0xFFF0A12E) to Color(0xFFE28E0B)),
    Triple("purple", R.string.accent_purple, Color(0xFFB48CFF) to Color(0xFF7C3AED)),
    Triple("blue", R.string.accent_blue, Color(0xFF6CA8FF) to Color(0xFF2563EB)),
    Triple("green", R.string.accent_green, Color(0xFF5FCB86) to Color(0xFF15803D)),
    Triple("rose", R.string.accent_rose, Color(0xFFFF7A90) to Color(0xFFE11D48)),
    Triple("teal", R.string.accent_teal, Color(0xFF3CC8C0) to Color(0xFF0F766E)),
)

/** [base] with the chosen accent; text on the accent is dark or white, whichever reads better. */
fun JtvColors.withAccent(key: String?): JtvColors {
    val a = ACCENTS.firstOrNull { it.first == key } ?: return this
    val acc = if (isDark) a.third.first else a.third.second
    val lum = 0.2126f * acc.red + 0.7152f * acc.green + 0.0722f * acc.blue
    return copy(acc = acc, accTx = if (lum > 0.45f) Color(0xFF141414) else Color(0xFFFFFFFF))
}

/**
 * Google Sans (OFL), one static file per weight, subset to Latin + punctuation + Hindi letters
 * (third_party/fonts/build_google_sans.py). Any other script falls back to the system font.
 */
object JtvFonts {
    val text = FontFamily(
        Font(R.font.jtv_sans_regular, FontWeight.Normal),
        Font(R.font.jtv_sans_medium, FontWeight.Medium),
        Font(R.font.jtv_sans_semibold, FontWeight.SemiBold),
        Font(R.font.jtv_sans_bold, FontWeight.Bold),
    )
    /** Numbers and the clock (always used with tabular figures). */
    val wide = FontFamily(Font(R.font.jtv_sans_bold, FontWeight.Bold))
}

enum class FormFactor { Tv, Phone, Tablet }

val LocalJtvColors = staticCompositionLocalOf { JtvDark }
val LocalFormFactor = staticCompositionLocalOf { FormFactor.Tv }
val LocalAccentKey = staticCompositionLocalOf<String?> { null }

object Jtv {
    val colors: JtvColors @Composable @ReadOnlyComposable get() = LocalJtvColors.current
    val form: FormFactor @Composable @ReadOnlyComposable get() = LocalFormFactor.current
    val isTv: Boolean @Composable @ReadOnlyComposable get() = LocalFormFactor.current == FormFactor.Tv
    /** Phone held sideways: uses the tablet-style rail/card layouts (the screen is short, not narrow). */
    val isPhoneLandscape: Boolean @Composable @ReadOnlyComposable get() =
        LocalFormFactor.current == FormFactor.Phone &&
            androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    /** Narrow phone layout (portrait): bottom tabs, full-width lists and dialogs. */
    val isPhonePortrait: Boolean @Composable @ReadOnlyComposable get() =
        LocalFormFactor.current == FormFactor.Phone && !isPhoneLandscape
}

/** The player is always dark, whatever the app theme. */
@Composable
fun JtvDarkOnly(content: @Composable () -> Unit) {
    val accent = LocalAccentKey.current
    CompositionLocalProvider(LocalJtvColors provides JtvDark.withAccent(accent), content = content)
}
