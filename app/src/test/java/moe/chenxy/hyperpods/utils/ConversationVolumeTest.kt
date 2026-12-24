package moe.chenxy.hyperpods.utils

import org.junit.Assert.*
import org.junit.Test

class ConversationVolumeTest {
    private var volume = 10
    private var playing = true
    private val controller = ConversationVolume({ volume }, { volume = it }, { playing })

    private fun finishFade() {
        var guard = 0
        while (controller.step() && guard++ < 20) Unit
    }

    @Test fun speechFadesDownToTwentyPercentAndConversationEndRestoresIt() {
        assertTrue(controller.duck())
        assertEquals(9, volume)
        finishFade()
        assertEquals(2, volume)
        assertTrue(controller.restore())
        assertEquals(3, volume)
        finishFade()
        assertEquals(10, volume)
        assertFalse(controller.hasOwnership)
    }

    @Test fun repeatedSpeechEventsDoNotRestartOrLowerVolumeAgain() {
        controller.duck()
        finishFade()
        assertEquals(2, volume)
        assertFalse(controller.duck())
        assertEquals(2, volume)
        controller.restore()
        finishFade()
        assertEquals(10, volume)
        assertFalse(controller.restore())
        assertEquals(10, volume)
    }

    @Test fun aManualChangeDuringDuckingIsNotUndoneByRepeatedSpeechReports() {
        controller.duck()
        controller.step()
        volume = 6
        assertFalse(controller.step())
        assertFalse(controller.duck())
        assertEquals(6, volume)
        assertFalse(controller.restore())
        assertFalse(controller.hasOwnership)
        assertTrue(controller.duck())
        finishFade()
        assertEquals(1, volume)
    }

    @Test fun manualVolumeChangesArePreserved() {
        controller.duck()
        finishFade()
        volume = 5
        assertFalse(controller.duck())
        assertEquals(5, volume)
        assertFalse(controller.duck())
        assertEquals(5, volume)
        assertFalse(controller.restore())
        assertEquals(5, volume)
        assertFalse(controller.hasOwnership)
        // The next conversation starts from the volume the user chose.
        assertTrue(controller.duck())
        finishFade()
        assertEquals(1, volume)
    }

    @Test fun disablingOrDisconnectingRestoresOnce() {
        controller.duck()
        finishFade()
        controller.reset()
        controller.reset()
        assertEquals(10, volume)
    }

    @Test fun changingOutputsDiscardsTheOldTargetEvenWhenVolumesHappenToMatch() {
        controller.duck()
        finishFade()
        controller.restore()
        controller.reset(restore = false)
        val interrupted = volume
        assertFalse(controller.hasOwnership)
        volume = 15
        controller.duck()
        assertEquals(13, volume)
        controller.reset()
        assertEquals(15, volume)
        assertTrue(interrupted < 10)
    }

    @Test fun idleMediaDoesNotStartFade() {
        playing = false
        assertFalse(controller.duck())
        assertEquals(10, volume)
        assertFalse(controller.hasOwnership)
        assertFalse(controller.step())
    }

    @Test fun aNewConversationDuringRestorationKeepsTheOriginalTarget() {
        controller.duck()
        finishFade()
        controller.restore()
        controller.step()
        val halfway = volume
        assertTrue(halfway in 3..8)
        assertTrue(controller.duck())
        finishFade()
        assertEquals(2, volume)
        controller.restore()
        finishFade()
        assertEquals(10, volume)
    }

    @Test fun aManualChangeDuringTheFadeStopsAutomaticRestoration() {
        controller.duck()
        finishFade()
        controller.restore()
        controller.step()
        volume = 5
        assertFalse(controller.step())
        controller.reset()
        assertEquals(5, volume)
    }

    @Test fun disablingDuringTheFadeRestoresImmediatelyOnce() {
        controller.duck()
        finishFade()
        controller.restore()
        controller.step()
        controller.reset()
        assertEquals(10, volume)
        assertFalse(controller.step())
    }

    @Test fun aRejectedVolumeStepCannotLeaveAnEndlessLoop() {
        var reject = false
        val limited = ConversationVolume({ volume }, { if (!reject) volume = it }, { true })
        limited.duck()
        finishFade()
        reject = true
        assertFalse(limited.restore())
        assertFalse(limited.step())
        assertFalse(limited.hasOwnership)
    }

    @Test fun highResolutionVolumeFadesInAtMostTenStepsEachWay() {
        volume = 150
        controller.duck()
        var downSteps = 1
        while (controller.step() && downSteps <= 10) downSteps++
        assertEquals(30, volume)
        assertTrue(downSteps <= 10)
        controller.restore()
        var upSteps = 1
        while (controller.step() && upSteps <= 10) upSteps++
        assertEquals(150, volume)
        assertTrue(upSteps <= 10)
    }
}
