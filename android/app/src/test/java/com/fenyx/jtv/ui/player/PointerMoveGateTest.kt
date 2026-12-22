package com.fenyx.jtv.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerMoveGateTest {

    @Test
    fun firstSightingOnlyAnchors() {
        val g = PointerMoveGate(24f)
        assertFalse(g.moved(500f, 300f))
    }

    @Test
    fun jitterAndSamePositionMovesAreIgnored() {
        val g = PointerMoveGate(24f)
        g.moved(500f, 300f)
        repeat(50) { i ->
            assertFalse(g.moved(500f + (i % 5), 300f - (i % 7)))
        }
        assertFalse(g.moved(500f, 300f)) // synthetic same-position move
    }

    @Test
    fun realMovementCountsAndReanchors() {
        val g = PointerMoveGate(24f)
        g.moved(500f, 300f)
        assertTrue(g.moved(530f, 300f))
        // Anchored at the new place: small moves from there are jitter again.
        assertFalse(g.moved(540f, 305f))
        assertTrue(g.moved(560f, 300f))
    }

    @Test
    fun slowDriftAddsUpFromTheAnchor() {
        val g = PointerMoveGate(24f)
        g.moved(0f, 0f)
        assertFalse(g.moved(10f, 0f))
        assertFalse(g.moved(20f, 0f))
        assertTrue(g.moved(25f, 0f))
    }

    @Test
    fun diagonalUsesDistance() {
        val g = PointerMoveGate(24f)
        g.moved(0f, 0f)
        assertFalse(g.moved(16f, 16f)) // ~22.6 px
        assertTrue(g.moved(18f, 18f)) // ~25.5 px
    }

    @Test
    fun reanchorAfterBackNeedsRealMovementAgain() {
        val g = PointerMoveGate(24f)
        g.moved(0f, 0f)
        g.moved(20f, 0f) // under the threshold: still anchored at 0
        g.reanchor() // Back hid the overlay: anchor where the pointer is now (20, 0)
        assertFalse(g.moved(30f, 0f)) // 10 px from the new anchor (would be 30 from the old)
        assertTrue(g.moved(45f, 0f))
    }

    @Test
    fun reanchorBeforeAnySightingIsHarmless() {
        val g = PointerMoveGate(24f)
        g.reanchor()
        assertFalse(g.moved(100f, 100f))
        assertTrue(g.moved(200f, 100f))
    }
}
