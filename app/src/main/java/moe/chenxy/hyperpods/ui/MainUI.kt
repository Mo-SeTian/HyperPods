package moe.chenxy.hyperpods.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import moe.chenxy.hyperpods.MainActivity
import moe.chenxy.hyperpods.R
import moe.chenxy.hyperpods.pods.NoiseControlMode
import moe.chenxy.hyperpods.utils.AACPManager
import moe.chenxy.hyperpods.utils.CustomEq
import moe.chenxy.hyperpods.utils.CustomEqState
import moe.chenxy.hyperpods.utils.AppPreferences
import moe.chenxy.hyperpods.utils.HyperPodsBroadcasts
import moe.chenxy.hyperpods.utils.PodsSettings
import moe.chenxy.hyperpods.utils.LowBatterySettings
import moe.chenxy.hyperpods.utils.data.BatteryParams
import moe.chenxy.hyperpods.utils.data.EarDetectionParams
import moe.chenxy.hyperpods.utils.data.HyperPodsAction
import moe.chenxy.hyperpods.utils.data.HyperPodsPrefsKey
import moe.chenxy.hyperpods.utils.HeadGestureMediaAction
import moe.chenxy.hyperpods.ui.components.DashboardNavigation
import moe.chenxy.hyperpods.ui.components.ModuleWarningCard
import moe.chenxy.hyperpods.ui.components.rememberModuleCheck
import moe.chenxy.hyperpods.utils.ModuleStatus
import moe.chenxy.hyperpods.utils.ListeningPosition
import top.yukonga.miuix.kmp.basic.Scaffold

var currentPodsInfo by mutableStateOf<AACPManager.Companion.AirPodsInformation?>(null)

fun sendBooleanSetting(context: Context, prefKey: String, value: Boolean) {
    sendPodsSetting(context, prefKey, if (value) 1 else 2)
}

fun sendPodsSetting(context: Context, prefKey: String, value: Int) {
    HyperPodsBroadcasts.send(context, Intent(HyperPodsAction.ACTION_PODS_SETTINGS_CHANGED)
        .putExtra("key", prefKey).putExtra("value", value), HyperPodsBroadcasts.BLUETOOTH)
}

fun sendAdaptiveAudioLevel(context: Context, level: Float) {
    sendPodsSetting(context, HyperPodsPrefsKey.ADAPTIVE_AUDIO_LEVEL, ListeningPosition.wireStrength(level))
}

@Composable
fun MainUI() {
    val mainActivity = LocalActivity.current as? MainActivity
    val homeRequested = mainActivity?.homeRequested == true
    val pagerState = rememberPagerState(pageCount = { 2 })
    val moduleCheck = rememberModuleCheck()

    val mainTitle = remember { mutableStateOf("") }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    val initialPolicy = remember(context) { AppPreferences.read(context) }
    val earDetectionEnable = remember { mutableStateOf(initialPolicy.earDetection) }
    val earDetectionParams = remember { mutableStateOf(EarDetectionParams((-1).toByte(), (-1).toByte())) }
    val batteryParams = remember { mutableStateOf(BatteryParams()) }
    val autoSwitchToSpeaker = remember { mutableStateOf(initialPolicy.switchSpeaker) }
    val settings = remember { mutableStateMapOf<String, Int>() }
    var pendingSettings by remember { mutableStateOf<Set<String>>(emptySet()) }
    val settingFeedback = remember { mutableStateMapOf<String, String>() }
    var customEqState by remember { mutableStateOf(CustomEqState()) }
    var conversationPhoneVolume by remember { mutableStateOf(initialPolicy.conversationVolume) }
    var conversationPauseMedia by remember { mutableStateOf(initialPolicy.conversationPauseMedia) }
    var headGestures by remember { mutableStateOf(initialPolicy.headGestures) }
    var headGestureMedia by remember { mutableStateOf(initialPolicy.headGestureMedia) }
    var headGestureMediaScreenOffPause by remember { mutableStateOf(initialPolicy.headGestureMediaScreenOffPause) }
    var headGestureNod by remember { mutableIntStateOf(initialPolicy.headGestureNod) }
    var headGestureShake by remember { mutableIntStateOf(initialPolicy.headGestureShake) }
    var lowBatterySettings by remember { mutableStateOf(initialPolicy.lowBattery) }
    var diagnostics by remember { mutableStateOf<Bundle?>(null) }
    val personlizedVolume = remember { mutableStateOf(false) }
    val adaptiveAudioLevel = remember { mutableFloatStateOf(0.5f) }
    val adjustVolumeBySwiper = remember { mutableStateOf(false) }
    val conversationAwareness = remember { mutableStateOf(false) }
    val noiseCancellationSingleAirPod = remember { mutableStateOf(false) }
    val canShowDetailPage = remember { mutableStateOf(false) }
    LaunchedEffect(homeRequested, canShowDetailPage.value) {
        if (homeRequested) {
            pagerState.scrollToPage(0)
            if (!canShowDetailPage.value) mainActivity?.consumeHomeRequest()
        }
    }
    val ancMode = remember { mutableStateOf<NoiseControlMode?>(null) }
    val microphoneMode = remember { mutableStateOf(0) }

    DisposableEffect(context, lifecycle) {
        val broadcastReceiver = object : BroadcastReceiver() {
            override fun onReceive(p0: Context?, p1: Intent?) {
                if (!HyperPodsBroadcasts.isTrusted(context, this, HyperPodsBroadcasts.BLUETOOTH)) return
                when (p1?.action) {
                    HyperPodsAction.ACTION_PODS_DIAGNOSTICS -> {
                        diagnostics = p1.getBundleExtra("diagnostics")
                    }
                    HyperPodsAction.ACTION_PODS_ANC_CHANGED -> {
                        val status = p1.getIntExtra("status", 0)
                        if (status !in 1..NoiseControlMode.entries.size) return
                        ancMode.value =
                            NoiseControlMode.entries[status - 1]
                    }

                    HyperPodsAction.ACTION_EAR_DETECTION_STATUS_CHANGED -> {
                        earDetectionParams.value =
                            p1.getParcelableExtra("status", EarDetectionParams::class.java) ?: return
                    }

                    HyperPodsAction.ACTION_PODS_BATTERY_CHANGED -> {
                        batteryParams.value = p1.getParcelableExtra("status", BatteryParams::class.java) ?: return
                    }

                    HyperPodsAction.ACTION_PODS_CONNECTED -> {
                        val deviceInfo = p1.getParcelableExtra("device_info", AACPManager.Companion.AirPodsInformation::class.java)
                        val deviceName = p1.getStringExtra("device_name")
                        mainTitle.value = deviceInfo?.name ?: (deviceName ?: "")
                        canShowDetailPage.value = true
                        currentPodsInfo = deviceInfo
                    }

                    HyperPodsAction.ACTION_PODS_SETTINGS_STATE -> {
                        val bundle = p1.getBundleExtra("settings") ?: return
                        customEqState = p1.getParcelableExtra("custom_eq_state", CustomEqState::class.java) ?: CustomEqState()
                        settings.clear()
                        bundle.keySet().filter { it in PodsSettings.identifiers }.forEach { settings[it] = bundle.getInt(it) }
                        // A recovered channel starts with an empty cache; do not
                        // carry a previous session's failure into fresh reports.
                        settingFeedback.keys.retainAll(settings.keys + PodsSettings.RENAME +
                            listOfNotNull(PodsSettings.CUSTOM_EQ.takeIf { customEqState.value != null || customEqState.revision > 0 }))
                        pendingSettings = p1.getStringArrayListExtra("pending")?.toSet().orEmpty()
                        val unconfirmed = p1.getStringArrayListExtra("unconfirmed")?.toSet().orEmpty()
                        if (customEqState.value != null && settingFeedback[PodsSettings.CUSTOM_EQ] !in listOf("write_failed", "invalid"))
                            settingFeedback[PodsSettings.CUSTOM_EQ] = if (customEqState.unconfirmed) "sent" else "reported"
                        settings.keys.forEach { key ->
                            if (settingFeedback[key] !in listOf("write_failed", "timeout", "invalid"))
                                settingFeedback[key] = if (key in unconfirmed || key in pendingSettings) "sent" else "reported"
                        }
                        personlizedVolume.value = settings[HyperPodsPrefsKey.PERSONLIZED_VOLUME] == 1
                        conversationAwareness.value = settings[HyperPodsPrefsKey.CONVERSATION_AWARENESS] == 1
                        adjustVolumeBySwiper.value = settings[HyperPodsPrefsKey.ADJUST_VOLUME_BY_SWIPER] == 1
                        noiseCancellationSingleAirPod.value = settings[HyperPodsPrefsKey.SINGLE_POD_ANC] == 1
                        adaptiveAudioLevel.floatValue = ListeningPosition.levelFromWire(settings[HyperPodsPrefsKey.ADAPTIVE_AUDIO_LEVEL] ?: 50)
                        microphoneMode.value = PodsSettings.microphoneIndex(settings[HyperPodsPrefsKey.MICROPHONE_MODE]) ?: 0
                        ancMode.value = settings[PodsSettings.NOISE_MODE]?.let { NoiseControlMode.entries.getOrNull(it - 1) }
                    }

                    HyperPodsAction.ACTION_PODS_SETTING_RESULT -> {
                        val key = p1.getStringExtra("key") ?: return
                        val status = p1.getStringExtra("status") ?: return
                        if (key in PodsSettings.identifiers || key == PodsSettings.RENAME || key == PodsSettings.CUSTOM_EQ) settingFeedback[key] = status
                        if (!p1.getBooleanExtra("pending", false)) {
                            val success = p1.getBooleanExtra("success", false)
                            if (!success || status == "confirmed" && key != HyperPodsPrefsKey.ALLOW_OFF_OPTION) {
                                val message = when {
                                    status == "interrupted" -> R.string.control_recovery_interrupted
                                    status == "write_failed" -> R.string.setting_write_failed
                                    status == "invalid" -> R.string.setting_invalid
                                    !success -> R.string.setting_failed
                                    key == PodsSettings.RENAME -> R.string.setting_applied
                                    else -> R.string.setting_confirmed
                                }
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            }
                        }
                    }

                    HyperPodsAction.ACTION_PODS_DISCONNECTED -> {
                        mainTitle.value = ""
                        canShowDetailPage.value = false
                        currentPodsInfo = null
                        batteryParams.value = BatteryParams()
                        earDetectionParams.value = EarDetectionParams((-1).toByte(), (-1).toByte())
                        ancMode.value = null
                        settings.clear()
                        customEqState = CustomEqState()
                        pendingSettings = emptySet()
                        settingFeedback.clear()
                        mainActivity?.onPodsDisconnected(p1.getBooleanExtra("initialization_failed", false))
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            this.addAction(HyperPodsAction.ACTION_PODS_ANC_CHANGED)
            this.addAction(HyperPodsAction.ACTION_EAR_DETECTION_STATUS_CHANGED)
            this.addAction(HyperPodsAction.ACTION_PODS_BATTERY_CHANGED)
            this.addAction(HyperPodsAction.ACTION_PODS_CONNECTED)
            this.addAction(HyperPodsAction.ACTION_PODS_DISCONNECTED)
            this.addAction(HyperPodsAction.ACTION_PODS_SETTINGS_STATE)
            this.addAction(HyperPodsAction.ACTION_PODS_SETTING_RESULT)
            this.addAction(HyperPodsAction.ACTION_PODS_DIAGNOSTICS)
        }
        var registered = false
        fun register() {
            if (registered) return
            context.registerReceiver(broadcastReceiver, filter, Context.RECEIVER_EXPORTED)
            registered = true
            AppPreferences.publish(context, AppPreferences.read(context))
            HyperPodsBroadcasts.send(context, Intent(HyperPodsAction.ACTION_PODS_UI_INIT), HyperPodsBroadcasts.BLUETOOTH)
        }
        fun unregister() {
            if (!registered) return
            runCatching { context.unregisterReceiver(broadcastReceiver) }
            registered = false
        }
        val observer = LifecycleEventObserver { _, _ ->
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) register() else unregister()
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) register()
        onDispose {
            lifecycle.removeObserver(observer)
            unregister()
            currentPodsInfo = null
        }
    }

    fun setAncMode(mode: NoiseControlMode) {
        Intent(HyperPodsAction.ACTION_ANC_SELECT).apply {
            this.putExtra("status", mode.ordinal + 1)
            HyperPodsBroadcasts.send(context, this, HyperPodsBroadcasts.BLUETOOTH)
        }
    }

    fun savePolicy(snapshot: AppPreferences.Snapshot): Boolean {
        if (!AppPreferences.save(context, snapshot)) {
            Toast.makeText(context, R.string.setting_write_failed, Toast.LENGTH_LONG).show()
            return false
        }
        AppPreferences.publish(context, snapshot)
        return true
    }

    fun setEarDetection(main: Boolean, disconnect: Boolean) {
        if (savePolicy(AppPreferences.read(context).copy(earDetection = main, switchSpeaker = disconnect))) {
            earDetectionEnable.value = main
            autoSwitchToSpeaker.value = disconnect
        }
    }

    fun renameAirPods(it: String) {
        HyperPodsBroadcasts.send(context, Intent(HyperPodsAction.ACTION_PODS_RENAME)
            .putExtra("name", it), HyperPodsBroadcasts.BLUETOOTH)
    }

    fun onMicrophoneModeChange(it: Int) {
        PodsSettings.microphoneValue(it)?.let { value -> sendPodsSetting(context, HyperPodsPrefsKey.MICROPHONE_MODE, value) }
    }

    fun onListeningModeChange(it: Byte) {
        sendPodsSetting(context, HyperPodsPrefsKey.LISTENING_MODE_BYTE, it.toInt() and 0xff)
    }

    fun onNoiseCancellationSingleAirPodChange(it: Boolean) {
        sendBooleanSetting(context, HyperPodsPrefsKey.SINGLE_POD_ANC, it)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            DashboardNavigation(pagerState)
        },
    ) { padding ->
        AppHorizontalPager(
            modifier = Modifier.imePadding(),
            pagerState = pagerState,
            padding = padding,
            canShowDetailPage = canShowDetailPage.value,
            homeRequested = homeRequested,
            onHomeOpened = { mainActivity?.consumeHomeRequest() },
            deviceName = mainTitle.value,
            batteryParams = batteryParams.value,
            earDetectionParams = earDetectionParams.value,
            earDetectionEnable = earDetectionEnable.value,
            onEarDetectionChanged = {
                setEarDetection(it, autoSwitchToSpeaker.value)
            },
            autoSwitchToSpeaker = autoSwitchToSpeaker.value,
            onAutoSwitchToSpeakerChange = {
                setEarDetection(earDetectionEnable.value, it)
            },
            personlizedVolume = personlizedVolume.value,
            onPersonlizedVolumeChange = {
                sendBooleanSetting(context, HyperPodsPrefsKey.PERSONLIZED_VOLUME, it)
            },
            conversationAwareness = conversationAwareness.value,
            onConversationAwarenessChange = {
                sendBooleanSetting(context, HyperPodsPrefsKey.CONVERSATION_AWARENESS, it)
            },
            adjustVolumeBySwiper = adjustVolumeBySwiper.value,
            onAdjustVolumeBySwiperChange = {
                sendBooleanSetting(context, HyperPodsPrefsKey.ADJUST_VOLUME_BY_SWIPER, it)
            },
            adaptiveAudioLevel = adaptiveAudioLevel.floatValue,
            onAdaptiveAudioLevelChange = {
                sendAdaptiveAudioLevel(context, it)
            },
            ancMode = ancMode.value,
            onAncModeChange = {
                setAncMode(it)
            },
            onNameChange = {
                renameAirPods(it)
            },
            microphoneMode = microphoneMode.value,
            onMicrophoneModeChange = {
                onMicrophoneModeChange(it)
            },
            onListeningModeChange = {
                onListeningModeChange(it)
            },
            onNoiseCancellationSingleAirPodChange = {
                onNoiseCancellationSingleAirPodChange(it)
            },
            noiseCancellationSingleAirPod = noiseCancellationSingleAirPod.value,
            settings = settings, pendingSettings = pendingSettings,
            customEqState = customEqState,
            onCustomEqChange = { value, session ->
                HyperPodsBroadcasts.send(context, Intent(HyperPodsAction.ACTION_PODS_SETTINGS_CHANGED)
                    .putExtra("key", PodsSettings.CUSTOM_EQ).putExtra("custom_eq", value)
                    .putExtra("session", session), HyperPodsBroadcasts.BLUETOOTH)
            },
            settingFeedback = settingFeedback,
            lowBatterySettings = lowBatterySettings,
            onLowBatterySettingsChange = {
                if (savePolicy(AppPreferences.read(context).copy(lowBattery = it))) lowBatterySettings = it
            },
            conversationPhoneVolume = conversationPhoneVolume,
            conversationPauseMedia = conversationPauseMedia,
            onConversationPauseMediaChange = {
                if (savePolicy(AppPreferences.read(context).copy(conversationPauseMedia = it))) conversationPauseMedia = it
            },
            headGestures = headGestures,
            onHeadGesturesChange = {
                if (savePolicy(AppPreferences.read(context).copy(headGestures = it))) headGestures = it
            },
            headGestureMedia = headGestureMedia,
            onHeadGestureMediaChange = {
                if (savePolicy(AppPreferences.read(context).copy(headGestureMedia = it))) headGestureMedia = it
            },
            headGestureMediaScreenOffPause = headGestureMediaScreenOffPause,
            onHeadGestureMediaScreenOffPauseChange = {
                if (savePolicy(AppPreferences.read(context).copy(headGestureMediaScreenOffPause = it)))
                    headGestureMediaScreenOffPause = it
            },
            headGestureNod = headGestureNod,
            onHeadGestureNodChange = {
                if (savePolicy(AppPreferences.read(context).copy(headGestureNod = it))) headGestureNod = it
            },
            headGestureShake = headGestureShake,
            onHeadGestureShakeChange = {
                if (savePolicy(AppPreferences.read(context).copy(headGestureShake = it))) headGestureShake = it
            },
            onConversationPhoneVolumeChange = {
                if (savePolicy(AppPreferences.read(context).copy(conversationVolume = it))) conversationPhoneVolume = it
            },
            onAllowOffChange = { sendBooleanSetting(context, HyperPodsPrefsKey.ALLOW_OFF_OPTION, it) },
            onSettingChange = { key, value -> sendPodsSetting(context, key, value) },
            diagnostics = diagnostics,
            desktopEntry = mainActivity?.keepOpenOnDisconnect == true,
            moduleCheck = moduleCheck.check,
            onModuleCheck = moduleCheck::retry,
        )
    }
}

@Composable
fun AppHorizontalPager(
    modifier: Modifier = Modifier,
    pagerState: PagerState,
    padding: PaddingValues,
    canShowDetailPage: Boolean,
    batteryParams: BatteryParams,
    earDetectionParams: EarDetectionParams,
    earDetectionEnable: Boolean,
    onEarDetectionChanged: (Boolean) -> Unit,
    autoSwitchToSpeaker: Boolean,
    onAutoSwitchToSpeakerChange: (Boolean) -> Unit,
    personlizedVolume: Boolean,
    onPersonlizedVolumeChange: (Boolean) -> Unit,
    conversationAwareness: Boolean,
    onConversationAwarenessChange: (Boolean) -> Unit,
    adjustVolumeBySwiper: Boolean,
    onAdjustVolumeBySwiperChange: (Boolean) -> Unit,
    adaptiveAudioLevel: Float,
    onAdaptiveAudioLevelChange: (Float) -> Unit,
    ancMode: NoiseControlMode?,
    onAncModeChange: (NoiseControlMode) -> Unit,
    onNameChange: (String) -> Unit,
    microphoneMode: Int,
    onMicrophoneModeChange: (Int) -> Unit,
    onListeningModeChange: (Byte) -> Unit,
    onNoiseCancellationSingleAirPodChange: (Boolean) -> Unit,
    noiseCancellationSingleAirPod: Boolean,
    deviceName: String = "",
    settings: Map<String, Int> = emptyMap(),
    pendingSettings: Set<String> = emptySet(),
    settingFeedback: Map<String, String> = emptyMap(),
    lowBatterySettings: LowBatterySettings = LowBatterySettings(),
    onLowBatterySettingsChange: (LowBatterySettings) -> Unit = {},
    conversationPhoneVolume: Boolean = true,
    onConversationPhoneVolumeChange: (Boolean) -> Unit = {},
    conversationPauseMedia: Boolean = false,
    onConversationPauseMediaChange: (Boolean) -> Unit = {},
    headGestures: Boolean = false,
    onHeadGesturesChange: (Boolean) -> Unit = {},
    headGestureMedia: Boolean = false,
    onHeadGestureMediaChange: (Boolean) -> Unit = {},
    headGestureMediaScreenOffPause: Boolean = false,
    onHeadGestureMediaScreenOffPauseChange: (Boolean) -> Unit = {},
    headGestureNod: Int = HeadGestureMediaAction.PLAY_PAUSE.id,
    onHeadGestureNodChange: (Int) -> Unit = {},
    headGestureShake: Int = HeadGestureMediaAction.NEXT.id,
    onHeadGestureShakeChange: (Int) -> Unit = {},
    onAllowOffChange: (Boolean) -> Unit = {},
    onSettingChange: (String, Int) -> Unit = { _, _ -> },
    diagnostics: Bundle? = null,
    customEqState: CustomEqState = CustomEqState(),
    onCustomEqChange: (CustomEq, Long) -> Unit = { _, _ -> },
    desktopEntry: Boolean = false,
    moduleCheck: ModuleStatus.Check = ModuleStatus.Check(),
    onModuleCheck: () -> Unit = {},
    homeRequested: Boolean = false,
    onHomeOpened: () -> Unit = {},
) {
    HorizontalPager(
        state = pagerState,
        modifier = modifier,
        pageContent = { page ->
            when (page) {
                0 -> Crossfade(canShowDetailPage, label = "MainUIShowDetailAnim") { value ->
                        if (value) {
                            PodDetailPage(
                                homeNotice = {
                                    if (moduleCheck.issue != null) ModuleWarningCard(moduleCheck, onModuleCheck)
                                },
                                conversationPauseMedia = conversationPauseMedia,
                                onConversationPauseMediaChange = onConversationPauseMediaChange,
                                settings = settings, pendingSettings = pendingSettings, onAllowOffChange = onAllowOffChange,
                                settingFeedback = settingFeedback, conversationPhoneVolume = conversationPhoneVolume,
                                lowBatterySettings = lowBatterySettings, onLowBatterySettingsChange = onLowBatterySettingsChange,
                                onConversationPhoneVolumeChange = onConversationPhoneVolumeChange,
                                headGestures = headGestures, onHeadGesturesChange = onHeadGesturesChange,
                                headGestureMedia = headGestureMedia, onHeadGestureMediaChange = onHeadGestureMediaChange,
                                headGestureMediaScreenOffPause = headGestureMediaScreenOffPause,
                                onHeadGestureMediaScreenOffPauseChange = onHeadGestureMediaScreenOffPauseChange,
                                headGestureNod = headGestureNod, onHeadGestureNodChange = onHeadGestureNodChange,
                                headGestureShake = headGestureShake, onHeadGestureShakeChange = onHeadGestureShakeChange,
                                onSettingChange = onSettingChange, diagnostics = diagnostics,
                                customEqState = customEqState, onCustomEqChange = onCustomEqChange,
                                padding = padding,
                                batteryParams = batteryParams,
                                earDetectionParams = earDetectionParams,
                                earDetectionEnable = earDetectionEnable,
                                onEarDetectionChanged = onEarDetectionChanged,
                                autoSwitchToSpeaker = autoSwitchToSpeaker,
                                onAutoSwitchToSpeakerChange = onAutoSwitchToSpeakerChange,
                                personlizedVolume = personlizedVolume,
                                onPersonlizedVolumeChange = onPersonlizedVolumeChange,
                                conversationAwareness = conversationAwareness,
                                onConversationAwarenessChange = onConversationAwarenessChange,
                                adjustVolumeBySwiper = adjustVolumeBySwiper,
                                onAdjustVolumeBySwiperChange = onAdjustVolumeBySwiperChange,
                                adaptiveAudioLevel = adaptiveAudioLevel,
                                onAdaptiveAudioLevelChange = onAdaptiveAudioLevelChange,
                                ancMode = ancMode,
                                onAncModeChange = onAncModeChange,
                                podsInfo = currentPodsInfo,
                                deviceName = deviceName,
                                isActive = pagerState.currentPage == 0,
                                homeRequested = homeRequested,
                                onHomeOpened = onHomeOpened,
                                onNameChange = onNameChange,
                                microphoneMode = microphoneMode,
                                onMicrophoneModeChange = onMicrophoneModeChange,
                                onListeningModeChange = onListeningModeChange,
                                onNoiseCancellationSingleAirPodChange = onNoiseCancellationSingleAirPodChange,
                                noiseCancellationSingleAirPod = noiseCancellationSingleAirPod,
                            )
                        } else {
                            ModuleWaitingPage(padding, desktopEntry, moduleCheck, onModuleCheck)
                        }
                    }

                1 -> AboutPage(
                    padding = padding, podsInfo = currentPodsInfo, diagnostics = diagnostics, isActive = pagerState.currentPage == 1, moduleStatus = moduleCheck
                )
            }
        }
    )
}

//@Composable
//@Preview
//fun PodDetailPreview() {
//    val ancMode = remember { mutableStateOf(NoiseControlMode.OFF) }
//    val earDetectionEnable = remember { mutableStateOf(true) }
//    val autoSwitchToSpeaker = remember { mutableStateOf(true) }
//    val earDetectionParams = remember { mutableStateOf(EarDetectionParams()) }
//    val batteryParams = remember { mutableStateOf(BatteryParams()) }
//    AppTheme {
//        Scaffold {
//            PodDetailPage(
//                topAppBarScrollBehavior = MiuixScrollBehavior(rememberTopAppBarState()),
//                padding = PaddingValues(),
//                earDetectionParams = earDetectionParams.value,
//                batteryParams = batteryParams.value,
//                earDetectionEnable = earDetectionEnable.value,
//                onEarDetectionChanged = { earDetectionEnable.value = it },
//                autoSwitchToSpeaker = autoSwitchToSpeaker.value,
//                onAutoSwitchToSpeakerChange = { autoSwitchToSpeaker.value = it },
//                ancMode = ancMode.value,
//                onAncModeChange = { ancMode.value = it },
//            )
//        }
//    }
//}

@Composable
fun Dp.dpToPx() = with(LocalDensity.current) { this@dpToPx.toPx() }


@Composable
fun Int.pxToDp() = with(LocalDensity.current) { this@pxToDp.toDp() }

@Composable
fun Float.pxToDp() = with(LocalDensity.current) { this@pxToDp.toDp() }
