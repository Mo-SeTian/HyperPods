package moe.chenxy.hyperpods.utils

import moe.chenxy.hyperpods.utils.AACPManager.Companion.ControlCommandIdentifiers as Id
import moe.chenxy.hyperpods.utils.data.HyperPodsPrefsKey as Key

/** Wire values are kept separate from UI indices and local wear-policy preferences. */
object PodsSettings {
    const val NOISE_MODE = "noise_mode"
    const val RENAME = "rename"
    const val CUSTOM_EQ = "custom_eq"
    val identifiers = mapOf(
        NOISE_MODE to Id.LISTENING_MODE,
        Key.PERSONLIZED_VOLUME to Id.ADAPTIVE_VOLUME_CONFIG,
        Key.CONVERSATION_AWARENESS to Id.CONVERSATION_DETECT_CONFIG,
        Key.SLEEP_DETECTION to Id.SLEEP_DETECTION_CONFIG,
        Key.ADAPTIVE_AUDIO_LEVEL to Id.AUTO_ANC_STRENGTH,
        Key.ADJUST_VOLUME_BY_SWIPER to Id.VOLUME_SWIPE_MODE,
        Key.LISTENING_MODE_BYTE to Id.LISTENING_MODE_CONFIGS,
        Key.SINGLE_POD_ANC to Id.ONE_BUD_ANC_MODE,
        Key.MICROPHONE_MODE to Id.MIC_MODE,
        Key.ALLOW_OFF_OPTION to Id.ALLOW_OFF_OPTION,
        Key.PRESS_SPEED to Id.DOUBLE_CLICK_INTERVAL,
        Key.HOLD_DURATION to Id.CLICK_HOLD_INTERVAL,
        Key.SWIPE_SPEED to Id.VOLUME_SWIPE_INTERVAL,
        Key.CHIME_VOLUME to Id.CHIME_VOLUME,
    )

    // LibrePods publishes these controls after a successful write. A later headset
    // report is still authoritative; sending is not evidence that firmware applied it.
    val optimistic = setOf(Key.PERSONLIZED_VOLUME, Key.CONVERSATION_AWARENESS, Key.SLEEP_DETECTION,
        Key.MICROPHONE_MODE, Key.LISTENING_MODE_BYTE, Key.CHIME_VOLUME,
        Key.ADJUST_VOLUME_BY_SWIPER, Key.SINGLE_POD_ANC, Key.ALLOW_OFF_OPTION, Key.ADAPTIVE_AUDIO_LEVEL)
    // Some firmware never reports these newer options. They must not block
    // battery, the settings page or the existing initial-status recovery loop.
    val optionalReports = setOf(Key.SLEEP_DETECTION, Key.ALLOW_OFF_OPTION)

    fun keyFor(identifier: Byte): String? = identifiers.entries.find { it.value.value == identifier }?.key

    fun knownValue(key: String, value: Int): Boolean = when (key) {
        NOISE_MODE -> value in 1..4
        Key.MICROPHONE_MODE -> value in 0..2
        Key.ADAPTIVE_AUDIO_LEVEL -> value in 0..100
        Key.CHIME_VOLUME -> value in 0..100
        Key.PRESS_SPEED, Key.HOLD_DURATION -> value in 0..2
        Key.SWIPE_SPEED -> value in 1..3
        Key.LISTENING_MODE_BYTE -> value in 1..15
        else -> key in identifiers && (value == 1 || value == 2)
    }

    fun supports(key: String, model: AirPodsBase?): Boolean {
        model ?: return false
        return when (key) {
            NOISE_MODE, Key.LISTENING_MODE_BYTE -> Capability.LISTENING_MODE in model.capabilities
            // A single-body headset has no second earbud to keep noise cancellation on.
            Key.SINGLE_POD_ANC -> Capability.LISTENING_MODE in model.capabilities && !model.isOverEar
            Key.PERSONLIZED_VOLUME -> Capability.ADAPTIVE_VOLUME in model.capabilities
            Key.CONVERSATION_AWARENESS -> Capability.CONVERSATION_AWARENESS in model.capabilities
            Key.SLEEP_DETECTION -> Capability.SLEEP_DETECTION in model.capabilities
            Key.ADAPTIVE_AUDIO_LEVEL -> Capability.ADAPTIVE_AUDIO in model.capabilities
            Key.ADJUST_VOLUME_BY_SWIPER -> Capability.SWIPE_FOR_VOLUME in model.capabilities
            // Over-ear headsets support the Off setting but do not have the
            // loud-sound-reduction capability that used to gate it.
            Key.ALLOW_OFF_OPTION -> Capability.LISTENING_MODE in model.capabilities &&
                (Capability.LOUD_SOUND_REDUCTION in model.capabilities || model.isOverEar)
            // PodTide's A3454 profile has no microphone-side setting; headset
            // reports would not contain it and the write would be ignored.
            Key.MICROPHONE_MODE -> !model.isOverEar
            Key.PRESS_SPEED, Key.HOLD_DURATION -> model !is AirPods && model !is AirPods2
            Key.SWIPE_SPEED -> Capability.SWIPE_FOR_VOLUME in model.capabilities
            Key.CHIME_VOLUME -> true
            // Loud-sound reduction requires a separate ATT connection, which is not implemented.
            else -> false
        }
    }

    fun allowedNoiseModes(model: AirPodsBase?, values: Map<String, Int>): Set<Int> {
        val actual = model ?: return emptySet()
        if (!supports(NOISE_MODE, actual)) return emptySet()
        val allowOff = values[Key.ALLOW_OFF_OPTION]
        return buildSet {
            // Over-ear headsets support Off even when older firmware omits the
            // permission report. An explicit disabled report still wins.
            if (!supports(Key.ALLOW_OFF_OPTION, actual) || allowOff == 1 ||
                actual.isOverEar && allowOff == null) add(1)
            add(2)
            add(3)
            if (Capability.ADAPTIVE_AUDIO in actual.capabilities) add(4)
        }
    }

    fun validValue(key: String, value: Int, model: AirPodsBase?, values: Map<String, Int>): Boolean {
        if (!supports(key, model)) return false
        return when (key) {
            NOISE_MODE -> value in allowedNoiseModes(model, values)
            Key.MICROPHONE_MODE -> value in 0..2
            Key.ADAPTIVE_AUDIO_LEVEL -> value in 0..100
            Key.CHIME_VOLUME -> value in 0..100
            Key.PRESS_SPEED, Key.HOLD_DURATION -> value in 0..2
            Key.SWIPE_SPEED -> value in 1..3
            Key.LISTENING_MODE_BYTE -> {
                val mask = allowedNoiseModes(model, values).fold(0) { acc, mode -> acc or (1 shl (mode - 1)) }
                value in 1..15 && value and mask == value && Integer.bitCount(value) >= 2
            }
            else -> value == 1 || value == 2
        }
    }

    fun microphoneIndex(wireValue: Int?): Int? = when (wireValue) { 0 -> 0; 2 -> 1; 1 -> 2; else -> null }
    fun microphoneValue(index: Int): Int? = when (index) { 0 -> 0; 1 -> 2; 2 -> 1; else -> null }
}
