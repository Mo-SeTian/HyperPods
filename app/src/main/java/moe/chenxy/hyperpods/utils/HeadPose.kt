/*
 * Relative pose calculation adapted from LibrePods v1.0.4 utils/HeadOrientation.kt.
 * Copyright (C) 2025 LibrePods contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Distributed without warranty under GPL version 3 or later.
 * See <https://www.gnu.org/licenses/>.
 */
package moe.chenxy.hyperpods.utils

import kotlin.math.abs

/** Reverse-engineered relative estimates, not calibrated physical Euler angles.
 * Motion at 51/53 is kept separate from pose at 45/47. */
class HeadPose {
    data class Sample(val pitch: Float, val yaw: Float, val calibrated: Boolean,
        val horizontal: Int, val vertical: Int)
    private val calibration = ArrayDeque<Pair<Int, Int>>()
    private var calibrated = false
    private var neutral2 = 0f
    private var neutral3 = 0f
    private var hasPrevious = false
    private var previous2 = 0
    private var previous3 = 0

    fun reset() {
        calibration.clear()
        calibrated = false
        neutral2 = 0f
        neutral3 = 0f
        hasPrevious = false
    }

    fun process(packet: ByteArray): Sample? = process(HeadTrackingCodec.parseMotion(packet))

    fun process(motion: HeadTrackingCodec.Motion?): Sample? {
        motion ?: return null
        if (abs(motion.horizontal) > 6000 || abs(motion.vertical) > 6000) return null
        val o2 = motion.rotationB
        val o3 = motion.rotationC
        if (hasPrevious && (abs(o2 - previous2) > 32768 || abs(o3 - previous3) > 32768)) {
            // The reverse-engineered fields are not proven cyclic Euler angles.
            // Recalibrate on a signed-boundary discontinuity, rather than inventing a wrap formula.
            reset()
        }
        hasPrevious = true
        previous2 = o2
        previous3 = o3
        if (!calibrated) {
            calibration.addLast(o2 to o3)
            while (calibration.maxOf { it.first } - calibration.minOf { it.first } > 640 ||
                calibration.maxOf { it.second } - calibration.minOf { it.second } > 640) calibration.removeFirst()
            if (calibration.size >= 10) {
                neutral2 = calibration.map { it.first }.average().toFloat()
                neutral3 = calibration.map { it.second }.average().toFloat()
                calibrated = true
                calibration.clear()
            } else return Sample(0f, 0f, false, motion.horizontal, motion.vertical)
        }
        val d2 = o2 - neutral2
        val d3 = o3 - neutral3
        return Sample((d2 + d3) / 2f / 32000f * 180f,
            (d2 - d3) / 2f / 32000f * 180f, calibrated,
            motion.horizontal, motion.vertical)
    }
}
