package moe.chenxy.hyperpods.utils

import org.junit.Assert.*
import org.junit.Test

class PodsIslandLayoutTest {
    @Test fun musicCoexistenceRemovesOnlySurplusWidthAndKeepsTheCameraFixed() {
        val old = PodsIslandLayout(160, 100, 300, 280)
        val fixed = old.symmetric(false)!!
        assertEquals(PodsIslandLayout(100, 100, 240, 340), fixed)
        assertEquals(old.x + old.left, fixed.x + fixed.left)
        assertEquals(old.width - old.left - old.right, fixed.width - fixed.left - fixed.right)
        assertEquals(old.x + old.width, fixed.x + fixed.width)
        assertNull(fixed.symmetric(false)) // A second update cannot shrink it again.
    }

    @Test fun rtlKeepsThePhysicalCameraPositionWithoutMovingTheMusicBubble() {
        val old = PodsIslandLayout(160, 100, 300, 280)
        val fixed = old.symmetric(true)!!
        assertEquals(PodsIslandLayout(100, 100, 240, 280), fixed)
        assertEquals(old.x + old.right, fixed.x + fixed.right)
    }

    @Test fun eitherLongerSideCanBeTrimmedWithoutAssumingABatteryDigitCount() {
        assertEquals(PodsIslandLayout(80, 80, 200, 20), PodsIslandLayout(80, 100, 220, 20).symmetric(false))
        assertEquals(PodsIslandLayout(80, 80, 200, 40), PodsIslandLayout(80, 100, 220, 20).symmetric(true))
    }

    @Test fun incompleteAndAlreadySymmetricMeasurementsAreLeftToTheSystem() {
        for (value in listOf(PodsIslandLayout(0, 100, 140, 0), PodsIslandLayout(100, -1, 140, 0),
            PodsIslandLayout(100, 100, 240, 0), PodsIslandLayout(160, 100, 250, 0)))
            assertNull(value.symmetric(false))
    }

    @Test fun unequalBatteryDigitCountsMustNotBeCroppedToForceSymmetry() {
        val old = PodsIslandLayout(160, 100, 300, 280)
        assertNotNull(old.symmetric(false, contentWidth = 100))
        assertNull(old.symmetric(false, contentWidth = 110))
    }

    @Test fun hyperOs3CoexistenceAdoptsTheNormalGeometryAndItsRounding() {
        // Actual measurements with 97% on the right: normal X is (1080-357)/2=361,
        // while trimming the 39px surplus from the coexistence state gives 362.
        val normal = PodsIslandLayout(147, 147, 357, 361)
        assertEquals(normal, PodsIslandLayout(186, 147, 396, 323).adoptingNormal(normal))

        // Both sides "--": normal width stays at the 251px system minimum.
        val minimum = PodsIslandLayout(94, 94, 251, 414)
        assertEquals(minimum, PodsIslandLayout(118, 79, 260, 391).adoptingNormal(minimum))
    }

    @Test fun invalidNormalGeometryIsNotUsed() {
        val old = PodsIslandLayout(186, 147, 396, 323)
        for (normal in listOf(PodsIslandLayout(0, 0, 0, 0), PodsIslandLayout(147, 100, 357, 361),
            PodsIslandLayout(94, 94, 188, 414), PodsIslandLayout(-1, -1, 200, 0)))
            assertNull(old.adoptingNormal(normal))
    }
}
