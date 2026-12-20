package moe.chenxy.hyperpods.pods

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class BatteryNotificationTest {
    private val parser = AirPodsNotifications.BatteryNotification

    @Before fun reset() = parser.reset()

    private fun packet(vararg batteries: Battery): ByteArray {
        return byteArrayOf(4, 0, 4, 0, 4, 0, batteries.size.toByte()) + batteries.flatMap {
            listOf(it.component.toByte(), 1, it.level.toByte(), it.status.toByte(), 0)
        }.toByteArray()
    }

    @Test fun partialReportsOnlyRefreshTheirOwnValidTimestamp() {
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 65, BatteryStatus.NOT_CHARGING)), 1000)
        parser.setBattery(packet(Battery(BatteryComponent.CASE, 91, BatteryStatus.CHARGING)), 2000)
        assertEquals(1000L, parser.lastValidReportAt(BatteryComponent.LEFT))
        assertEquals(1000L, parser.lastValidReportAt(BatteryComponent.RIGHT))
        assertEquals(2000L, parser.lastValidReportAt(BatteryComponent.CASE))
    }

    @Test fun pendingDisconnectedInvalidAndMalformedRecordsNeverRenewCachedBatteryAge() {
        val valid = packet(Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING))
        parser.setBattery(valid, 1000)
        for (status in listOf(BatteryStatus.NEED_AGAIN, BatteryStatus.DISCONNECTED)) {
            parser.setBattery(packet(Battery(BatteryComponent.LEFT, 0, status)), 2000)
            assertEquals(82, parser.getBattery()[0].level)
            assertEquals(1000L, parser.lastValidReportAt(BatteryComponent.LEFT))
        }
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 101, BatteryStatus.NOT_CHARGING)), 3000)
        assertEquals(1000L, parser.lastValidReportAt(BatteryComponent.LEFT))
        assertFalse(parser.setBattery(valid.copyOf(11), 4000))
        assertEquals(1000L, parser.lastValidReportAt(BatteryComponent.LEFT))
        parser.reset()
        assertEquals(0L, parser.lastValidReportAt(BatteryComponent.LEFT))
    }

    @Test fun repeatedValidAndZeroPercentReportsRenewTheirTimestamp() {
        val packet = packet(Battery(BatteryComponent.RIGHT, 0, BatteryStatus.NOT_CHARGING))
        parser.setBattery(packet, 1000)
        parser.setBattery(packet, 2000)
        assertEquals(2000L, parser.lastValidReportAt(BatteryComponent.RIGHT))
        assertEquals(0L, parser.lastValidReportAt(BatteryComponent.LEFT))
    }

    @Test fun firstEarRecordDefinesPrimaryWithoutReorderingPhysicalBatteryValues() {
        parser.setBattery(packet(
            Battery(BatteryComponent.CASE, 91, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 65, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING)))
        assertEquals(BatteryComponent.RIGHT, parser.primaryComponent)
        assertEquals(listOf(82, 65, 91), parser.getBattery().map { it.level })
        parser.setBattery(packet(
            Battery(BatteryComponent.LEFT, 81, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 64, BatteryStatus.NOT_CHARGING)))
        assertEquals(BatteryComponent.LEFT, parser.primaryComponent)
        assertEquals(listOf(81, 64, 91), parser.getBattery().map { it.level })
    }

    @Test fun caseOnlyUpdateKeepsPrimaryAndSingleEarReportCanChangeIt() {
        parser.setBattery(packet(Battery(BatteryComponent.RIGHT, 65, BatteryStatus.NOT_CHARGING)))
        parser.setBattery(packet(Battery(BatteryComponent.CASE, 91, BatteryStatus.NOT_CHARGING)))
        assertEquals(BatteryComponent.RIGHT, parser.primaryComponent)
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING)))
        assertEquals(BatteryComponent.LEFT, parser.primaryComponent)
    }

    @Test fun primaryRoleUsesReportOrderEvenForPendingOrDisconnectedRecords() {
        for (status in listOf(BatteryStatus.NEED_AGAIN, BatteryStatus.DISCONNECTED)) {
            parser.setBattery(packet(Battery(BatteryComponent.RIGHT, 0, status),
                Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING)))
            assertEquals(BatteryComponent.RIGHT, parser.primaryComponent)
        }
    }

    @Test fun invalidBatteryPacketCannotReplacePrimaryRole() {
        parser.setBattery(packet(Battery(BatteryComponent.RIGHT, 65, BatteryStatus.NOT_CHARGING)))
        assertFalse(parser.setBattery(packet(Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING)).copyOf(11)))
        assertEquals(BatteryComponent.RIGHT, parser.primaryComponent)
    }

    @Test fun fastRemovalDoesNotDiscardReadyEarWhenCaseOrOtherEarIsPending() {
        assertTrue(parser.setBattery(packet(
            Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 0, BatteryStatus.NEED_AGAIN),
            Battery(BatteryComponent.CASE, 0, BatteryStatus.NEED_AGAIN)
        )))
        val values = parser.getBattery()
        assertTrue(values[0].isAvailable)
        assertEquals(82, values[0].level)
        assertFalse(values[1].isAvailable)
        assertEquals(-1, values[1].level)
        assertFalse(values[2].isAvailable)
    }

    @Test fun zeroPercentAndSingleEarAreValidWithoutCase() {
        parser.setBattery(packet(
            Battery(BatteryComponent.LEFT, 0, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 0, BatteryStatus.DISCONNECTED),
            Battery(BatteryComponent.CASE, 0, BatteryStatus.DISCONNECTED)
        ))
        assertTrue(parser.getBattery()[0].isAvailable)
        assertEquals(0, parser.getBattery()[0].level)
        assertFalse(parser.getBattery()[1].isAvailable)
        assertFalse(parser.needsRefresh)
    }

    @Test fun airPodsMaxSingleHeadsetBatteryIsMirroredAndNotMistakenForAnEar() {
        val max = byteArrayOf(4, 0, 4, 0, 4, 0, 1, 1, 1, 100, 2, 1)
        assertTrue(parser.isBatteryData(max))
        assertFalse(parser.isSingleBattery)
        assertTrue(parser.setBattery(max, 1000))
        assertTrue(parser.isSingleBattery)
        assertEquals(listOf(100, 100, -1), parser.getBattery().map { it.level })
        assertEquals(BatteryComponent.LEFT, parser.primaryComponent)
        assertEquals(1000L, parser.lastValidReportAt(BatteryComponent.LEFT))
        assertEquals(1000L, parser.lastValidReportAt(BatteryComponent.RIGHT))
        assertTrue(parser.setBattery(packet(Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING)), 2000))
        assertFalse(parser.isSingleBattery)
        assertEquals(82, parser.getBattery()[0].level)
    }

    @Test fun singleAndTwoEarReportsAreAcceptedWithoutAChargingCase() {
        assertTrue(parser.setBattery(packet(Battery(BatteryComponent.LEFT, 82, BatteryStatus.NOT_CHARGING))))
        assertEquals(82, parser.getBattery()[0].level)
        assertFalse(parser.getBattery()[1].isAvailable)
        assertTrue(parser.setBattery(packet(
            Battery(BatteryComponent.RIGHT, 65, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.LEFT, 81, BatteryStatus.NOT_CHARGING))))
        assertEquals(listOf(81, 65, -1), parser.getBattery().map { it.level })
        assertFalse(parser.needsRefresh)
    }

    @Test fun partialUpdateKeepsTheOtherEarsLastReportButExplicitDisconnectHidesIt() {
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 80, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 70, BatteryStatus.NOT_CHARGING)))
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 79, BatteryStatus.NOT_CHARGING)))
        assertEquals(70, parser.getBattery()[1].level)
        assertTrue(parser.getBattery()[1].isAvailable)
        parser.setBattery(packet(Battery(BatteryComponent.RIGHT, 0, BatteryStatus.DISCONNECTED)))
        assertFalse(parser.getBattery()[1].isAvailable)
    }

    @Test fun pendingReadingDoesNotEraseBatteryDuringFastRemoval() {
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 80, BatteryStatus.NOT_CHARGING)))
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 0, BatteryStatus.NEED_AGAIN)))
        assertEquals(80, parser.getBattery()[0].level)
        assertTrue(parser.getBattery()[0].isAvailable)
        assertTrue(parser.needsRefresh)
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 79, BatteryStatus.NOT_CHARGING)))
        assertFalse(parser.needsRefresh)
    }

    @Test fun invalidCountAndTruncatedRecordsDoNotChangeTheCache() {
        parser.setBattery(packet(Battery(BatteryComponent.LEFT, 80, BatteryStatus.NOT_CHARGING)))
        val before = parser.getBattery()
        val report = packet(Battery(BatteryComponent.LEFT, 70, BatteryStatus.NOT_CHARGING))
        assertFalse(parser.setBattery(report.copyOf(11)))
        assertFalse(parser.setBattery(report.copyOf().apply { this[6] = 3 }))
        assertFalse(parser.setBattery(byteArrayOf(4, 0, 4, 0, 4, 0, 0)))
        assertFalse(parser.setBattery(packet(*Array(4) { Battery(BatteryComponent.LEFT, 50, BatteryStatus.NOT_CHARGING) })))
        assertEquals(before, parser.getBattery())
    }

    @Test fun reorderedPendingRecordsKeepTheCorrectEarCache() {
        parser.setBattery(packet(
            Battery(BatteryComponent.LEFT, 85, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 60, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.CASE, 95, BatteryStatus.CHARGING)
        ))
        parser.setBattery(packet(
            Battery(BatteryComponent.RIGHT, 0, BatteryStatus.NEED_AGAIN),
            Battery(BatteryComponent.LEFT, 80, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.CASE, 0, BatteryStatus.DISCONNECTED)
        ))
        assertEquals(listOf(80, 60, 95), parser.getBattery().map { it.level })
        assertTrue(parser.getBattery()[1].isAvailable)
        assertTrue(parser.needsRefresh)
    }

    @Test fun reconnectClearsPreviousDeviceBattery() {
        parser.setBattery(packet(
            Battery(BatteryComponent.LEFT, 85, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.RIGHT, 60, BatteryStatus.NOT_CHARGING),
            Battery(BatteryComponent.CASE, 95, BatteryStatus.CHARGING)
        ))
        parser.reset()
        assertTrue(parser.getBattery().all { it.level == -1 && !it.isAvailable })
        assertNull(parser.primaryComponent)
    }

    @Test fun truncatedPacketIsRejectedWithoutChangingState() {
        val before = parser.getBattery()
        assertFalse(parser.setBattery(byteArrayOf(4, 0, 4, 0, 4, 0)))
        assertEquals(before, parser.getBattery())
    }
}
