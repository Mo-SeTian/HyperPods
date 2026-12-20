/*
 * Head tracking packet handling adapted from PodTide's BuddySensorCodec.
 * Copyright (C) 2026 PodTide contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * This program is free software, distributed without any warranty; you may
 * redistribute it and/or modify it under the terms of the GNU General Public
 * License, version 3 or (at your option) any later version. See
 * <https://www.gnu.org/licenses/>.
 */
package moe.chenxy.hyperpods.utils

/**
 * RTBuddy SensorDataWX (`0x00100000`) head-tracking codec over AAP opcode `0x0017`.
 *
 * Newer H2 firmware (AirPods Max 2, AirPods 5 and later) does not hardcode the
 * `devmotion6` service to 14/16. The service is advertised in FIELD_DESCRIPTOR
 * (5) and may be requested with the AllDescriptorsRequest payload.
 *
 * Older firmware can keep using the legacy fixed offsets. The protobuf parser
 * reads the motion fields relative to the actual field payload, so variable
 * protobuf envelopes do not move the signed axes.
 */
object HeadTrackingCodec {
    private const val FIELD_SENSOR_STREAM = 3
    private const val FIELD_DESCRIPTOR = 5
    private const val FIELD_COMMAND = 7
    private const val FIELD_START_ACK = 9
    private const val FIELD_COMMAND_ACK = 12
    private const val MIN_MOTION_PAYLOAD_SIZE = 32
    private const val LEGACY_MOTION_PAYLOAD_SIZE = 58
    private val HEART_RATE_SERVICES = setOf(19, 20, 84)
    private val KNOWN_FALLBACK_MOTION_SERVICES = setOf(6, 14, 15, 16)
    private val SENSOR_WX_PREFIX = byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0, 0x10, 0)
    private val REMOTE_HID_PREFIX = byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0x08, 0, 0)
    private val LEGACY_PREFIX = byteArrayOf(4, 0, 4, 0, 0x17, 0)
    private const val REMOTE_HID_HEADER_SIZE = 12
    private const val REMOTE_HID_BODY_HEADER_SIZE = 4
    private const val REMOTE_HID_KIND_INPUT_REPORT = 2
    private const val REMOTE_HID_LENGTH_MASK = 0x3FFL
    private const val REMOTE_HID_TIMESTAMP_BIT = 1L shl 20

    /** Discovered `devmotion6` service ID. Cleared for every new control session. */
    @Volatile var discoveredMotionService: Int? = null
        private set

    /** Services advertised by FIELD_DESCRIPTOR in this session, for diagnostics. */
    @Volatile var advertisedServices: Set<Int> = emptySet()
        private set

    data class Metadata(
        val advertisedServices: Set<Int> = emptySet(),
        val motionServiceId: Int? = null,
        val ackServices: List<Int> = emptyList(),
    )

    data class Motion(
        val horizontal: Int,
        val vertical: Int,
        val rotationB: Int,
        val rotationC: Int,
    )

    fun reset() {
        discoveredMotionService = null
        advertisedServices = emptySet()
    }

    /** SensorDataWX `AllDescriptorsRequest` (protobuf field 4 empty message). */
    fun allDescriptorsRequest(): ByteArray =
        byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0, 0x10, 0, 2, 0, 0x22, 0)

    /**
     * Parses FIELD_DESCRIPTOR (5) and ACK metadata from a 0x0017 packet.
     * Updates the session's discovered service and advertised-service set.
     */
    fun observeMetadata(raw: ByteArray): Metadata? {
        if (!hasPrefix(raw, SENSOR_WX_PREFIX)) return null
        val top = sensorWxFields(raw) ?: return null
        val advertised = linkedSetOf<Int>()
        var motionService: Int? = null
        val acks = mutableListOf<Int>()

        for (field in top) {
            val bytes = field.bytes ?: continue
            when (field.number) {
                FIELD_DESCRIPTOR -> {
                    val nested = fields(bytes) ?: continue
                    val service = nested.lastOrNull { it.number == 1 }?.integer?.toInt() ?: continue
                    val descriptor = nested.lastOrNull { it.number == 2 }?.bytes ?: continue
                    if (service in 1..127) {
                        advertised += service
                        if (isMotionDescriptor(descriptor)) motionService = service
                    }
                }

                FIELD_START_ACK, FIELD_COMMAND_ACK -> {
                    val nested = fields(bytes) ?: continue
                    val service = nested.lastOrNull { it.number == 1 }?.integer?.toInt() ?: continue
                    if (service in 1..127) acks += service
                }
            }
        }

        if (advertised.isNotEmpty()) advertisedServices = advertisedServices + advertised
        motionService?.let { discoveredMotionService = it }
        if (advertised.isEmpty() && motionService == null && acks.isEmpty()) return null
        return Metadata(advertised, motionService, acks)
    }

    /**
     * Decodes a sensor packet using the dynamically discovered service when
     * known, otherwise PodTide's known legacy services and exact 58-byte block.
     * FIELD_SENSOR_STREAM (3) is accepted regardless of service.
     */
    @Synchronized
    fun parseMotion(raw: ByteArray): Motion? {
        if (hasPrefix(raw, SENSOR_WX_PREFIX) && scanSensorWxFrame(raw)) return scanResult.motion

        if (hasPrefix(raw, REMOTE_HID_PREFIX)) {
            return decodeRemoteHidMotion(raw)
        }

        // Keep accepting the older fixed-offset packets used by previous HyperPods
        // builds (and the test suite). A valid SensorDataWX frame never reaches here.
        if (raw.size >= 70 && hasPrefix(raw, LEGACY_PREFIX)) {
            return Motion(
                horizontal = i16(raw, 51),
                vertical = i16(raw, 53),
                rotationB = i16(raw, 45),
                rotationC = i16(raw, 47),
            )
        }
        return null
    }

    private class ProtoReader {
        private var data = ByteArray(0)
        private var limit = 0
        var offset = 0
        var valueStart = 0
        var valueEnd = 0

        fun reset(data: ByteArray, start: Int, end: Int) {
            this.data = data
            offset = start
            limit = end
        }

        fun varint(): Long? {
            var result = 0L
            for (index in 0..9) {
                if (offset >= limit) return null
                val byte = data[offset++].toInt() and 0xFF
                if (index == 9 && byte > 1) return null
                result = result or ((byte and 0x7F).toLong() shl (index * 7))
                if (byte and 0x80 == 0) return result
            }
            return null
        }

        fun lengthDelimited(): Boolean {
            val length = varint() ?: return false
            if (length < 0 || length > limit - offset) return false
            valueStart = offset
            valueEnd = offset + length.toInt()
            offset = valueEnd
            return true
        }

        fun skip(wireType: Int): Boolean = when (wireType) {
            0 -> varint() != null
            1 -> if (8 <= limit - offset) { offset += 8; true } else false
            2 -> lengthDelimited()
            5 -> if (4 <= limit - offset) { offset += 4; true } else false
            else -> false
        }
    }

    private class MotionScan {
        var valid = false
        var motion: Motion? = null
    }

    private val topReader = ProtoReader()
    private val commandReader = ProtoReader()
    private val scanResult = MotionScan()

    /** Reads a SensorDataWX frame in place. The metadata-only fields keep using fields(). */
    private fun scanSensorWxFrame(raw: ByteArray): Boolean {
        if (raw.size < 12) return false
        val declared = u16Le(raw, 10)
        if (declared <= 0 || declared > 4_098) return false
        val available = raw.size - 12
        if (declared <= 4_096 && declared <= available) {
            scanSensorWx(raw, 12, 12 + declared)
            if (scanResult.valid) return true
        }
        val adjusted = declared - 2
        if (adjusted in 1..4_096 && adjusted <= available) {
            scanSensorWx(raw, 12, 12 + adjusted)
            if (scanResult.valid) return true
        }
        return false
    }

    private fun scanSensorWx(raw: ByteArray, start: Int, end: Int) {
        scanResult.valid = false
        scanResult.motion = null
        var commandStart = -1
        var commandEnd = -1
        var streamStart = -1
        var streamEnd = -1
        topReader.reset(raw, start, end)
        while (topReader.offset < end) {
            val tag = topReader.varint() ?: return
            if (tag <= 0 || tag > Int.MAX_VALUE) return
            val number = (tag ushr 3).toInt()
            if (number == 0) return
            val wireType = (tag and 7).toInt()
            if (number == FIELD_COMMAND && wireType != 2) { commandStart = -1; commandEnd = -1 }
            if (number == FIELD_SENSOR_STREAM && wireType != 2) { streamStart = -1; streamEnd = -1 }
            when (wireType) {
                0 -> if (topReader.varint() == null) return
                2 -> {
                    if (!topReader.lengthDelimited()) return
                    when (number) {
                        FIELD_COMMAND -> { commandStart = topReader.valueStart; commandEnd = topReader.valueEnd }
                        FIELD_SENSOR_STREAM -> { streamStart = topReader.valueStart; streamEnd = topReader.valueEnd }
                    }
                }
                else -> if (!topReader.skip(wireType)) return
            }
        }
        scanResult.valid = true
        val expectedService = discoveredMotionService?.takeIf { it in 1..127 }
        if (commandStart >= 0) {
            var service: Int? = null
            var payloadStart = -1
            var payloadEnd = -1
            var commandValid = true
            commandReader.reset(raw, commandStart, commandEnd)
            while (commandReader.offset < commandEnd) {
                val tag = commandReader.varint() ?: run { commandValid = false; break }
                if (tag <= 0 || tag > Int.MAX_VALUE) { commandValid = false; break }
                val number = (tag ushr 3).toInt()
                if (number == 0) { commandValid = false; break }
                val wireType = (tag and 7).toInt()
                if (number == 1 && wireType != 0) service = null
                if (number == 3 && wireType != 2) { payloadStart = -1; payloadEnd = -1 }
                when (wireType) {
                    0 -> {
                        val value = commandReader.varint() ?: run { commandValid = false; break }
                        if (number == 1) service = value.toInt()
                    }
                    2 -> {
                        if (!commandReader.lengthDelimited()) { commandValid = false; break }
                        if (number == 3) { payloadStart = commandReader.valueStart; payloadEnd = commandReader.valueEnd }
                    }
                    else -> if (!commandReader.skip(wireType)) { commandValid = false; break }
                }
            }
            if (commandValid && service != null && payloadStart >= 0 && service in 1..127 &&
                service !in HEART_RATE_SERVICES) {
                val size = payloadEnd - payloadStart
                val matches = if (expectedService != null) {
                    service == expectedService && size >= MIN_MOTION_PAYLOAD_SIZE
                } else {
                    service in KNOWN_FALLBACK_MOTION_SERVICES && size == LEGACY_MOTION_PAYLOAD_SIZE
                }
                if (matches) {
                    scanResult.motion = sampleFromMotionBlock(raw, payloadStart)
                    return
                }
            }
        }
        if (streamStart >= 0 && streamEnd - streamStart >= MIN_MOTION_PAYLOAD_SIZE) {
            scanResult.motion = sampleFromMotionBlock(raw, streamStart)
        }
    }

    /** Apple RemoteHID input reports, used by older AirPods firmware. */
    private fun decodeRemoteHidMotion(raw: ByteArray): Motion? {
        val bodyEnd = remoteHidBodyEnd(raw) ?: return null
        var index = REMOTE_HID_HEADER_SIZE + REMOTE_HID_BODY_HEADER_SIZE
        while (index + 4 <= bodyEnd) {
            val header = u32Le(raw, index)
            val length = ((header ushr 7) and REMOTE_HID_LENGTH_MASK).toInt()
            if (length < 4 || index + length > bodyEnd) return null
            val kind = ((header ushr 17) and 0x07).toInt()
            if (kind == REMOTE_HID_KIND_INPUT_REPORT) {
                val hasTimestamp = (header and REMOTE_HID_TIMESTAMP_BIT) != 0L
                val motionOffset = index + 4 + if (hasTimestamp) 9 else 1
                val subEnd = index + length
                if (subEnd - motionOffset >= MIN_MOTION_PAYLOAD_SIZE) {
                    return sampleFromMotionBlock(raw, motionOffset)
                }
            }
            index += length
        }
        return null
    }

    private fun remoteHidBodyEnd(raw: ByteArray): Int? {
        if (raw.size < REMOTE_HID_HEADER_SIZE + REMOTE_HID_BODY_HEADER_SIZE) return null
        val bodyLength = u16Le(raw, 10)
        if (bodyLength < REMOTE_HID_BODY_HEADER_SIZE || bodyLength > 4_096) return null
        val bodyEnd = REMOTE_HID_HEADER_SIZE + bodyLength
        return if (bodyEnd <= raw.size) bodyEnd else null
    }

    private fun sampleFromMotionBlock(payload: ByteArray, baseOffset: Int = 0): Motion = Motion(
        horizontal = i16(payload, baseOffset + 28),
        vertical = i16(payload, baseOffset + 30),
        rotationB = i16(payload, baseOffset + 22),
        rotationC = i16(payload, baseOffset + 24),
    )

    private data class Field(val number: Int, val integer: Long? = null, val bytes: ByteArray? = null)

    /**
     * Parses SensorDataWX protobuf fields starting at byte 12. Supports both
     * declaredLength == protobuf.size and declaredLength == protobuf.size + 2
     * (firmware variants that include the 2-byte 0x0010 log type).
     */
    private fun sensorWxFields(raw: ByteArray): List<Field>? {
        if (raw.size < 12) return null
        val declared = u16Le(raw, 10)
        if (declared <= 0 || declared > 4_098) return null

        val available = raw.size - 12
        if (declared <= 4_096 && declared <= available) {
            fields(raw.copyOfRange(12, 12 + declared))?.let { return it }
        }
        val adjusted = declared - 2
        if (adjusted in 1..4_096 && adjusted <= available) {
            fields(raw.copyOfRange(12, 12 + adjusted))?.let { return it }
        }
        return null
    }

    private fun isMotionDescriptor(descriptor: ByteArray): Boolean {
        if (descriptor.isEmpty()) return false
        val ascii = String(descriptor, Charsets.ISO_8859_1).lowercase()
        if (ascii.contains("devmotion") || ascii.contains("motion6")) return true
        if (descriptor.size < 14) return false
        val utf16Le = buildString(descriptor.size / 2) {
            var i = 0
            while (i + 1 < descriptor.size) {
                val code = (descriptor[i].toInt() and 0xFF) or
                    ((descriptor[i + 1].toInt() and 0xFF) shl 8)
                append(code.toChar())
                i += 2
            }
        }.lowercase()
        if (utf16Le.contains("devmotion") || utf16Le.contains("motion6")) return true
        val utf16Be = buildString(descriptor.size / 2) {
            var i = 0
            while (i + 1 < descriptor.size) {
                val code = ((descriptor[i].toInt() and 0xFF) shl 8) or
                    (descriptor[i + 1].toInt() and 0xFF)
                append(code.toChar())
                i += 2
            }
        }.lowercase()
        return utf16Be.contains("devmotion") || utf16Be.contains("motion6")
    }

    private fun hasPrefix(raw: ByteArray, prefix: ByteArray): Boolean {
        if (raw.size < prefix.size) return false
        for (i in prefix.indices) if (raw[i] != prefix[i]) return false
        return true
    }

    private fun i16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) or (data[offset + 1].toInt() shl 8)).toShort().toInt()

    private fun u16Le(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

    private fun u32Le(data: ByteArray, offset: Int): Long =
        (data[offset].toLong() and 0xFF) or
            ((data[offset + 1].toLong() and 0xFF) shl 8) or
            ((data[offset + 2].toLong() and 0xFF) shl 16) or
            ((data[offset + 3].toLong() and 0xFF) shl 24)

    /** Bounded protobuf parser: skips unknown wire types instead of assuming offsets. */
    private fun fields(data: ByteArray): List<Field>? {
        var offset = 0
        fun readVarint(): Long? {
            var result = 0L
            for (index in 0..9) {
                if (offset >= data.size) return null
                val b = data[offset++].toInt() and 0xFF
                if (index == 9 && b > 1) return null
                result = result or ((b and 0x7F).toLong() shl (index * 7))
                if (b and 0x80 == 0) return result
            }
            return null
        }
        val result = mutableListOf<Field>()
        while (offset < data.size) {
            val tag = readVarint() ?: return null
            if (tag <= 0 || tag > Int.MAX_VALUE) return null
            val number = (tag ushr 3).toInt()
            if (number == 0) return null
            when ((tag and 7).toInt()) {
                0 -> result += Field(number, integer = readVarint() ?: return null)
                1, 5 -> {
                    val size = if (tag and 7 == 1L) 8 else 4
                    if (size > data.size - offset) return null
                    offset += size
                }
                2 -> {
                    val size = readVarint() ?: return null
                    if (size < 0 || size > data.size - offset) return null
                    result += Field(number, bytes = data.copyOfRange(offset, offset + size.toInt()))
                    offset += size.toInt()
                }
                else -> return null
            }
        }
        return result
    }
}
