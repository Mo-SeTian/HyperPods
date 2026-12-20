package moe.chenxy.hyperpods.utils

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class HeadTrackingCodecTest {
    private val prefix = byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0, 0x10, 0)

    @Before fun reset() = HeadTrackingCodec.reset()

    private fun packet(proto: ByteArray, declared: Int = proto.size): ByteArray =
        prefix + byteArrayOf((declared and 0xFF).toByte(), ((declared ushr 8) and 0xFF).toByte()) + proto

    private fun metadataPacket(service: Int, text: String = "devmotion6"): ByteArray {
        val descriptor = text.encodeToByteArray().flatMap { listOf(it, 0.toByte()) }.toByteArray()
        val desc = byteArrayOf(0x08, service.toByte(), 0x12, descriptor.size.toByte()) + descriptor
        val proto = byteArrayOf(0x2A, desc.size.toByte()) + desc
        return packet(proto)
    }

    private fun motionPayload(horizontal: Int, vertical: Int): ByteArray = ByteArray(36).also { block ->
        ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(22, 272)
            putShort(24, -1000)
            putShort(28, horizontal.toShort())
            putShort(30, vertical.toShort())
        }
    }

    private fun commandPacket(service: Int, block: ByteArray): ByteArray {
        val nested = byteArrayOf(0x08, service.toByte(), 0x1A, block.size.toByte()) + block
        return packet(byteArrayOf(0x3A, nested.size.toByte()) + nested)
    }

    @Test fun allDescriptorsRequestMatchesTheWireFormat() {
        assertArrayEquals(
            byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0, 0x10, 0, 2, 0, 0x22, 0),
            HeadTrackingCodec.allDescriptorsRequest())
    }

    @Test fun metadataDiscoversDevmotion6AndAcks() {
        val motion = "devmotion6".encodeToByteArray().flatMap { listOf(it, 0.toByte()) }.toByteArray()
        val accel = "accel3".toByteArray()
        val desc1 = byteArrayOf(0x08, 8, 0x12, accel.size.toByte()) + accel
        val desc2 = byteArrayOf(0x08, 22, 0x12, motion.size.toByte()) + motion
        val ack = byteArrayOf(0x08, 22)
        val proto = byteArrayOf(0x2A, desc1.size.toByte()) + desc1 +
            byteArrayOf(0x2A, desc2.size.toByte()) + desc2 +
            byteArrayOf(0x4A, ack.size.toByte()) + ack
        val metadata = HeadTrackingCodec.observeMetadata(packet(proto))
        assertEquals(22, metadata?.motionServiceId)
        assertEquals(setOf(8, 22), metadata?.advertisedServices)
        assertEquals(listOf(22), metadata?.ackServices)
        assertEquals(22, HeadTrackingCodec.discoveredMotionService)
        assertEquals(setOf(8, 22), HeadTrackingCodec.advertisedServices)
    }

    @Test fun dynamicServiceMotionWaitsForDiscoveryAndThenDecodesRelativeOffsets() {
        val block = motionPayload(1000, -1000)
        val raw = commandPacket(22, block)
        assertNull("service 22 is not a legacy fallback", HeadTrackingCodec.parseMotion(raw))
        HeadTrackingCodec.observeMetadata(metadataPacket(22))
        val motion = HeadTrackingCodec.parseMotion(raw)
        assertNotNull(motion)
        assertEquals(1000, motion!!.horizontal)
        assertEquals(-1000, motion.vertical)
        assertEquals(272, motion.rotationB)
        assertEquals(-1000, motion.rotationC)
    }

    @Test fun streamFieldAndPlusTwoDeclaredLengthDecodeWithoutDiscovery() {
        val block = motionPayload(-1000, 2000)
        val proto = byteArrayOf(0x1A, block.size.toByte()) + block
        val raw = packet(proto, proto.size + 2)
        val motion = HeadTrackingCodec.parseMotion(raw)
        assertNotNull(motion)
        assertEquals(-1000, motion!!.horizontal)
        assertEquals(2000, motion.vertical)
    }

    @Test fun legacyFixedOffsetPacketsStillDecode() {
        val raw = byteArrayOf(4, 0, 4, 0, 0x17, 0) + ByteArray(64)
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(45, 0x0110)
            putShort(47, (0xFC18).toShort())
            putShort(51, (-1234).toShort())
            putShort(53, 2345)
        }
        val motion = HeadTrackingCodec.parseMotion(raw)
        assertNotNull(motion)
        assertEquals(-1234, motion!!.horizontal)
        assertEquals(2345, motion.vertical)
        assertEquals(272, motion.rotationB)
        assertEquals(-1000, motion.rotationC)
    }

    @Test fun invalidSensorWxHeaderFallsBackToLegacyFixedOffsets() {
        val raw = byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0, 0x10, 0) + ByteArray(60)
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(45, 0x0110)
            putShort(47, (0xFC18).toShort())
            putShort(51, 321.toShort())
            putShort(53, -654)
        }
        val motion = HeadTrackingCodec.parseMotion(raw)
        assertNotNull(motion)
        assertEquals(321, motion!!.horizontal)
        assertEquals(-654, motion.vertical)
    }

    @Test fun remoteHidInputReportDecodes() {
        val block = motionPayload(1200, -800)
        val subLength = 4 + 1 + block.size
        val bodyLength = 4 + subLength
        val raw = ByteArray(12 + bodyLength)
        byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0x08, 0, 0).copyInto(raw)
        raw[10] = (bodyLength and 0xFF).toByte()
        raw[11] = ((bodyLength ushr 8) and 0xFF).toByte()
        val header = (subLength.toLong() shl 7) or (2L shl 17)
        for (i in 0..3) raw[16 + i] = ((header ushr (8 * i)) and 0xFF).toByte()
        block.copyInto(raw, 21)
        val motion = HeadTrackingCodec.parseMotion(raw)
        assertNotNull(motion)
        assertEquals(1200, motion!!.horizontal)
        assertEquals(-800, motion.vertical)
        assertEquals(272, motion.rotationB)
        assertEquals(-1000, motion.rotationC)
    }

    @Test fun metadataPacketDoesNotBecomeMotion() {
        assertNull(HeadTrackingCodec.parseMotion(metadataPacket(22)))
    }
}
