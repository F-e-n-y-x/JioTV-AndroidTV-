package com.fenyx.jtv.ui.player

/**
 * Tells real mouse / air-mouse movement from jitter (#57, #50). Air mice report a steady trickle of
 * tiny moves, and some boxes send synthetic moves at the same position; treating each as "the user
 * moved the pointer" kept the player chrome up forever and undid Back.
 *
 * A move counts only once the pointer is at least [thresholdPx] from the anchor; the anchor then moves
 * there. [reanchor] puts the anchor where the pointer is now (after Back hides the chrome), so only new
 * movement brings it back. Plain state, no Android types: unit-tested.
 */
internal class PointerMoveGate(private val thresholdPx: Float) {
    private var anchorX = Float.NaN
    private var anchorY = Float.NaN
    private var lastX = Float.NaN
    private var lastY = Float.NaN

    /** A pointer move to ([x], [y]): true when it is real movement. The first one seen only anchors. */
    fun moved(x: Float, y: Float): Boolean {
        lastX = x
        lastY = y
        if (anchorX.isNaN()) {
            anchorX = x
            anchorY = y
            return false
        }
        val dx = x - anchorX
        val dy = y - anchorY
        if (dx * dx + dy * dy < thresholdPx * thresholdPx) return false
        anchorX = x
        anchorY = y
        return true
    }

    /** Anchor at the last pointer position seen (nothing seen yet: the next move anchors). */
    fun reanchor() {
        anchorX = lastX
        anchorY = lastY
    }
}
