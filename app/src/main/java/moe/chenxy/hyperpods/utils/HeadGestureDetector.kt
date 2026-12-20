/*
 * Adapted from LibrePods v1.0.4 utils/GestureDetector.kt.
 * Copyright (C) 2025 LibrePods contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * This program is free software, distributed without any warranty; you may
 * redistribute it and/or modify it under the terms of the GNU General Public License,
 * version 3 or (at your option) any later version. See <https://www.gnu.org/licenses/>.
 */
package moe.chenxy.hyperpods.utils

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** LibrePods' three-sample smoothing, extremes, speed and confidence recognition,
 * without its service/UI/audio dependencies or polling coroutine. Feed only during
 * a ringing-call or explicit preview window. All calls are serialized by the connection owner.
 */
class HeadGestureDetector {
    enum class Gesture { NOD, SHAKE }
    data class Orientation(val horizontal: Int, val vertical: Int)

    companion object {
        fun orientation(packet: ByteArray): Orientation? =
            orientation(HeadTrackingCodec.parseMotion(packet))

        fun orientation(motion: HeadTrackingCodec.Motion?): Orientation? {
            motion ?: return null
            return Orientation(motion.horizontal, motion.vertical)
                .takeIf { abs(it.horizontal) <= 6000 && abs(it.vertical) <= 6000 }
        }
    }

    private class Axis {
        private val smoothing = DoubleArray(3)
        private var smoothingSize = 0
        private val values = DoubleArray(100)
        private var valuesHead = 0
        private var valuesSize = 0
        private val extremeValues = DoubleArray(8)
        private val extremeAt = LongArray(8)
        private var extremesHead = 0
        private var extremesSize = 0
        var increasing: Boolean? = null

        fun clear() {
            smoothingSize = 0
            valuesHead = 0
            valuesSize = 0
            extremesHead = 0
            extremesSize = 0
            increasing = null
        }

        private fun valueAt(index: Int): Double = values[(valuesHead + index) % values.size]
        private fun extremeAt(index: Int): Long = extremeAt[(extremesHead + index) % extremeAt.size]
        private fun extremeValue(index: Int): Double =
            extremeValues[(extremesHead + index) % extremeValues.size]

        private fun appendValue(value: Double) {
            if (valuesSize < values.size) {
                values[(valuesHead + valuesSize) % values.size] = value
                valuesSize++
            } else {
                values[valuesHead] = value
                valuesHead = (valuesHead + 1) % values.size
            }
        }

        fun add(value: Int, at: Long) {
            if (smoothingSize < smoothing.size) {
                smoothing[smoothingSize++] = value.toDouble()
            } else {
                smoothing[0] = smoothing[1]
                smoothing[1] = smoothing[2]
                smoothing[2] = value.toDouble()
            }
            var sum = 0.0
            for (index in 0 until smoothingSize) sum += smoothing[index]
            appendValue(sum / smoothingSize)

            while (extremesSize > 0 && at - extremeAt(0) > 3000) {
                extremesHead = (extremesHead + 1) % extremeAt.size
                extremesSize--
            }
            if (valuesSize < 4) return
            val base = valuesSize - 4
            var mean = 0.0
            for (index in base until valuesSize) mean += valueAt(index)
            mean /= 4.0
            var variance = 0.0
            for (index in base until valuesSize) {
                val difference = valueAt(index) - mean
                variance += difference * difference
            }
            variance /= 4.0
            val threshold = max(50.0, min(150.0, variance / 3))
            val previous = valueAt(valuesSize - 2)
            val current = valueAt(valuesSize - 1)
            val rising = increasing ?: (current > previous)
            if (rising && current < previous - threshold || !rising && current > previous + threshold) {
                if (abs(previous) > 400) {
                    if (extremesSize == extremeValues.size) {
                        extremesHead = (extremesHead + 1) % extremeValues.size
                        extremesSize--
                    }
                    val index = (extremesHead + extremesSize) % extremeValues.size
                    extremeValues[index] = previous
                    extremeAt[index] = at
                    extremesSize++
                }
                increasing = !rising
            } else increasing = rising
        }

        fun confidence(other: Axis): Double {
            if (extremesSize < 3) return 0.0
            val intervalCount = min(5, extremesSize - 1)
            val intervalStart = extremesSize - intervalCount
            var average = 0.0
            for (index in intervalStart until extremesSize) {
                average += (extremeAt(index) - extremeAt(index - 1)).toDouble()
            }
            average /= intervalCount
            val required = if (average < 300) 4 else 3
            if (extremesSize < required || average <= 0) return 0.0
            val recentStart = extremesSize - required
            for (index in recentStart + 1 until extremesSize) {
                if ((extremeValue(index - 1) > 0) == (extremeValue(index) > 0)) return 0.0
            }
            var amplitude = 0.0
            for (index in recentStart until extremesSize) amplitude += abs(extremeValue(index))
            amplitude /= required
            val axisAmplitude = averageAbs(values, valuesHead, valuesSize, required * 2)
            val otherAmplitude = averageAbs(other.values, other.valuesHead, other.valuesSize, required * 2)
            if (otherAmplitude.isFinite() && axisAmplitude <= otherAmplitude * 1.2) return 0.0
            val amplitudeFactor = min(1.0, amplitude / 600)
            var rhythmVariance = 0.0
            for (index in intervalStart until extremesSize) {
                val difference = (extremeAt(index) - extremeAt(index - 1)).toDouble() / average - 1
                rhythmVariance += difference * difference
            }
            rhythmVariance /= intervalCount
            val rhythm = max(0.0, 1 - min(1.0, rhythmVariance / 0.5))
            val isolation = min(1.0, amplitude / (otherAmplitude + 0.1) * 1.2)
            return amplitudeFactor * 0.4 + rhythm * 0.2 + 0.2 + isolation * 0.2
        }

        private fun averageAbs(values: DoubleArray, head: Int, size: Int, take: Int): Double {
            val count = min(take, size)
            if (count <= 0) return 0.0
            var sum = 0.0
            for (index in size - count until size) sum += abs(values[(head + index) % values.size])
            return sum / count
        }
    }

    private val horizontal = Axis()
    private val vertical = Axis()
    private var lastAt: Long? = null

    fun reset() {
        horizontal.clear()
        vertical.clear()
        lastAt = null
    }

    fun process(orientation: Orientation, at: Long): Gesture? {
        if (abs(orientation.horizontal.toLong()) > 6000 || abs(orientation.vertical.toLong()) > 6000) {
            reset()
            return null
        }
        // Never combine stale samples from a previous gesture, stalled stream or call.
        if (lastAt?.let { at <= it || at - it > 500 } == true) reset()
        lastAt = at
        horizontal.add(orientation.horizontal, at)
        vertical.add(orientation.vertical, at)
        val gesture = when {
            vertical.confidence(horizontal) >= 0.7 -> Gesture.NOD
            horizontal.confidence(vertical) >= 0.7 -> Gesture.SHAKE
            else -> null
        }
        if (gesture != null) reset()
        return gesture
    }
}
