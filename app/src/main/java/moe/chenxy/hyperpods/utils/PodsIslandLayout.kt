package moe.chenxy.hyperpods.utils

/** Phone coexistence geometry; the camera's physical position must not move. */
data class PodsIslandLayout(val left: Int, val right: Int, val width: Int, val x: Int) {
    fun symmetric(rtl: Boolean, contentWidth: Int = 0): PodsIslandLayout? {
        val half = minOf(left, right)
        val removed = maxOf(left, right) - half
        if (half <= 0 || half < contentWidth || removed == 0 || width <= left + right) return null
        return copy(left = half, right = half, width = width - removed,
            x = x + if (rtl) right - half else left - half)
    }

    /**
     * Android 16 / HyperOS 3 coexistence geometry: reuse the normal capsule's
     * fields verbatim. The framework derives its translation from the
     * difference between normal and coexistence fields, so even a one-pixel
     * rounding gap (or a width below the system minimum) shifts the whole
     * content away from the capsule and into the camera cutout.
     */
    fun adoptingNormal(normal: PodsIslandLayout): PodsIslandLayout? =
        normal.takeIf { it.left > 0 && it.right > 0 && it.left == it.right && it.width > it.left + it.right }
}