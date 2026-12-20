package moe.chenxy.hyperpods.utils

import moe.chenxy.hyperpods.utils.data.HyperPodsPrefsKey as Key
import org.junit.Assert.*
import org.junit.Test

class AirPodsMax2SupportTest {
    private val model = AirPodsModels.getModelByModelNumber("A3454")!!

    @Test fun identifiesA3454AsAnOverEarHeadset() {
        assertEquals("AirPodsMax2", model.javaClass.simpleName)
        assertEquals("AirPods Max 2", model.name)
        assertTrue(model.isOverEar)
        assertFalse(model.hasCase)
        assertNull(AirPodsModels.getModelByModelNumber("A3453"))
    }

    @Test fun exposesMax2ListeningAndSmartAudioFeatures() {
        assertEquals(setOf(
            Capability.LISTENING_MODE,
            Capability.CONVERSATION_AWARENESS,
            Capability.ADAPTIVE_AUDIO,
            Capability.ADAPTIVE_VOLUME,
            Capability.HEAD_GESTURES
        ), model.capabilities)
        assertTrue(PodsSettings.supports(Key.ALLOW_OFF_OPTION, model))
        assertEquals(setOf(1, 2, 3, 4), PodsSettings.allowedNoiseModes(model, emptyMap()))
        assertEquals(setOf(2, 3, 4), PodsSettings.allowedNoiseModes(model, mapOf(Key.ALLOW_OFF_OPTION to 2)))
        assertEquals(setOf(1, 2, 3, 4), PodsSettings.allowedNoiseModes(model, mapOf(Key.ALLOW_OFF_OPTION to 1)))
        assertTrue(PodsSettings.validValue(PodsSettings.NOISE_MODE, 1, model, emptyMap()))
        assertTrue(PodsSettings.validValue(PodsSettings.NOISE_MODE, 1, model, mapOf(Key.ALLOW_OFF_OPTION to 1)))
        assertTrue(Key.ALLOW_OFF_OPTION in PodsSettings.optionalReports)
        for (key in listOf(Key.PERSONLIZED_VOLUME, Key.CONVERSATION_AWARENESS)) {
            for (value in 1..2) assertTrue(PodsSettings.validValue(key, value, model, emptyMap()))
        }
        for (key in listOf(Key.PRESS_SPEED, Key.HOLD_DURATION)) {
            for (value in 0..2) assertTrue(PodsSettings.validValue(key, value, model, emptyMap()))
        }
        assertFalse(PodsSettings.supports(Key.MICROPHONE_MODE, model))
        for (key in listOf(Key.ADAPTIVE_AUDIO_LEVEL, Key.CHIME_VOLUME)) {
            assertTrue(PodsSettings.validValue(key, 0, model, emptyMap()))
            assertTrue(PodsSettings.validValue(key, 100, model, emptyMap()))
        }
        assertTrue(CustomEq.supportsModel(model))
    }

    @Test fun singleBodyDoesNotExposeSingleEarAncOrStemGestures() {
        assertFalse(PodsSettings.supports(Key.SINGLE_POD_ANC, model))
        assertFalse(PodsSettings.supports(Key.ADJUST_VOLUME_BY_SWIPER, model))
        assertFalse(PodsSettings.supports(Key.SWIPE_SPEED, model))
        assertFalse(PodsSettings.supports(Key.SLEEP_DETECTION, model))
        assertTrue(PodsSettings.supports(Key.ALLOW_OFF_OPTION, model))
        assertTrue(PodsSettings.supports(Key.LISTENING_MODE_BYTE, model))
    }
}
