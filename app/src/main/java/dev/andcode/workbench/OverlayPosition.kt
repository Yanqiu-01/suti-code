package dev.andcode.workbench

import kotlin.math.roundToInt

/** Keep the collapsed position when an expanded card temporarily needs more height. */
internal data class OverlayPosition(val owner: String, val right: Boolean = false, val fraction: Float = 0f) {
    fun top(safeTop: Int, safeBottom: Int, collapsedHeight: Int): Int {
        val travel = (safeBottom - safeTop - collapsedHeight).coerceAtLeast(0)
        return safeTop + (fraction.coerceIn(0f, 1f) * travel).roundToInt()
    }

    companion object {
        fun forRun(owner: String, saved: OverlayPosition?) = saved?.takeIf { it.owner == owner } ?: OverlayPosition(owner)
        fun capture(owner: String, right: Boolean, y: Int, safeTop: Int, safeBottom: Int, collapsedHeight: Int): OverlayPosition {
            val travel = (safeBottom - safeTop - collapsedHeight).coerceAtLeast(1)
            return OverlayPosition(owner, right, ((y - safeTop) / travel.toFloat()).coerceIn(0f, 1f))
        }
    }
}
