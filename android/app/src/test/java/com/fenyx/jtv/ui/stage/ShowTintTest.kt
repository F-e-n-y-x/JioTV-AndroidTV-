package com.fenyx.jtv.ui.stage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowTintTest {
    private fun fill(argb: Long) = IntArray(64) { argb.toInt() }
    private fun lum(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(c shr 16 and 0xFF) + 0.7152 * ch(c shr 8 and 0xFF) + 0.0722 * ch(c and 0xFF)
    }

    @Test fun greyPictureHasNoTint() {
        assertNull(tintOf(fill(0xFF808080), dark = true))
        assertNull(tintOf(IntArray(0), dark = true))
    }

    @Test fun keepsTheHue() {
        val red = tintOf(fill(0xFFE01010), dark = true)!!
        assertTrue((red shr 16 and 0xFF) > (red shr 8 and 0xFF) && (red shr 16 and 0xFF) > (red and 0xFF))
        val blue = tintOf(fill(0xFF1040E0), dark = true)!!
        assertTrue((blue and 0xFF) > (blue shr 16 and 0xFF))
        assertEquals(0xFF, blue ushr 24)
    }

    @Test fun colourWinsOverGrey() {
        val px = IntArray(100) { if (it < 80) 0xFFA0A0A0.toInt() else 0xFFD02020.toInt() }
        val t = tintOf(px, dark = true)
        assertNotNull(t)
        assertTrue((t!! shr 16 and 0xFF) > (t and 0xFF))
    }

    /** Secondary text (76% white / dark on the tint) must stay readable on every hue. */
    @Test fun textReadsOnEveryHue() {
        for (h in 0 until 360 step 15) {
            val rgb = java.awt.Color.HSBtoRGB(h / 360f, 1f, 1f)
            val dark = lum(tintOf(IntArray(16) { rgb }, dark = true)!!)
            assertTrue("dark hue $h", (0.5 + 0.05) / (dark + 0.05) >= 7.0)
            val light = lum(tintOf(IntArray(16) { rgb }, dark = false)!!)
            assertTrue("light hue $h", (light + 0.05) / (0.1 + 0.05) >= 4.5)
        }
    }
}
