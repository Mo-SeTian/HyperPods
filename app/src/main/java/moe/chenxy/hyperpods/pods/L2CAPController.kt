package moe.chenxy.hyperpods.pods

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.media.MediaRouter2.ScanToken
import android.media.RouteDiscoveryPreference
import android.os.ParcelUuid
import android.os.Bundle
import android.os.SystemClock
import android.telephony.TelephonyManager
import android.util.Log
import de.robv.android.xposed.XposedHelpers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import moe.chenxy.hyperpods.BuildConfig
import moe.chenxy.hyperpods.utils.AACPManager
import moe.chenxy.hyperpods.utils.CustomEq
import moe.chenxy.hyperpods.utils.CustomEqState
import moe.chenxy.hyperpods.utils.AACPWriter
import moe.chenxy.hyperpods.utils.AppPreferences
import moe.chenxy.hyperpods.utils.AirPods5
import moe.chenxy.hyperpods.utils.AirPods5WCC
import moe.chenxy.hyperpods.utils.AirPodsInstance
import moe.chenxy.hyperpods.utils.AirPodsMax2
import moe.chenxy.hyperpods.utils.AirPodsPro3
import moe.chenxy.hyperpods.utils.MediaControl
import moe.chenxy.hyperpods.utils.HeadGestureCalls
import moe.chenxy.hyperpods.utils.HeadTrackingStream
import moe.chenxy.hyperpods.utils.HeadTrackingPreview
import moe.chenxy.hyperpods.utils.Capability
import moe.chenxy.hyperpods.utils.PodsSettings
import moe.chenxy.hyperpods.utils.PodsIslandData
import moe.chenxy.hyperpods.utils.AirPodsModels
import moe.chenxy.hyperpods.utils.HeadTrackingCodec
import moe.chenxy.hyperpods.utils.ConversationVolume
import moe.chenxy.hyperpods.utils.ConversationMedia
import moe.chenxy.hyperpods.utils.DiagnosticsHistory
import moe.chenxy.hyperpods.utils.DiagnosticEvents
import moe.chenxy.hyperpods.utils.LowBatterySettings
import moe.chenxy.hyperpods.utils.HyperPodsBroadcasts
import moe.chenxy.hyperpods.utils.SystemApisUtils
import moe.chenxy.hyperpods.utils.SinglePodAnc
import moe.chenxy.hyperpods.utils.miuiStrongToast.MiuiStrongToastUtil
import moe.chenxy.hyperpods.utils.miuiStrongToast.MiuiStrongToastUtil.cancelPodsNotificationByMiuiBt
import moe.chenxy.hyperpods.utils.data.BatteryParams
import moe.chenxy.hyperpods.utils.data.EarDetectionParams
import moe.chenxy.hyperpods.utils.data.HyperPodsAction
import moe.chenxy.hyperpods.utils.data.HyperPodsPrefsKey
import moe.chenxy.hyperpods.utils.data.PodBatteryParams
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.collections.get
import kotlin.experimental.or

@SuppressLint("MissingPermission", "StaticFieldLeak")
object L2CAPController {
    private const val TAG = "HyperPods-L2CAPController"
    private const val MAX_CONTROL_RETRIES = 3
    private const val CONTROL_CONNECT_TIMEOUT_MS = 12000L
    private const val CASE_STATUS_QUIET_MS = 20000L

    // Basic Object
    private var socket: BluetoothSocket? = null
    private var mContext: Context? = null
    lateinit var mDevice: BluetoothDevice
    private val audioManager: AudioManager?
        get() = mContext?.getSystemService(AudioManager::class.java)
    private var appSettingsRevision = 0L

    private var aacpManager: AACPManager? = null
    private var customEqConnectionId = 0L
    private var connectionJob: Job? = null
    private var sessionId = 0L
    // Control recovery must not invalidate an in-flight transfer on the same audio connection.
    private var audioSessionId = 0L
    private var silentFrameProbeAudioSession: Long? = null
    private var recoveryState = ""
    private var recoveryTimeout: Job? = null
    private var recoveryProbePending = false
    private var conversationRecoveryWear: EarDetectionParams? = null
    private var conversationEndDuringRecovery = false
    private var caseProbeAudioSession: Long? = null
    private var connectionState = "disconnected"
    private var audioConnectionState = -1
    private var localControlClose: Pair<BluetoothSocket, String>? = null
    private var initialStatusRetries = 0
    private var lastStatusFailure = ""
    private var lastRecordedFailure = ""
    private var lastSettingKey = ""
    private var lastSettingStatus = ""
    private var lastDiagnostics: Bundle? = null
    private var lastTimelineState = ""
    private var lastTimelineStage = ""
    private var lastPrimaryComponent: Int? = null
    private var lastSettingsState: Pair<Triple<Map<String, Int>, Set<String>, Set<String>>, CustomEqState>? = null

//    private lateinit var mAirPodsInstance: AirPodsInstance

    private var scanToken: ScanToken? = null
    @Volatile var routes: List<MediaRoute2Info> = listOf()

    private lateinit var mediaRouter: MediaRouter2

    // Status
    private var mShowedConnectedToast = false
    private var lastCaseConnected = false
    @Volatile private var batteryStateValid = false
    private var earDetectionStateValid = false
    private var speakerSwitchJob: Job? = null
    private var switchedToSpeaker = false
    private var pendingAudioRoute: MediaRoute2Info? = null
    private var routeRetryJob: Job? = null
    private var routeTransferTimeout: Job? = null
    private var routeRetryCount = 0
    private var pausedAudio = false
    private var lastTempBatt = 0
    lateinit var currentEarDetectionParams: EarDetectionParams
    lateinit var currentBatteryParams: BatteryParams
    private var currentAnc: Int = 1
    private val singlePodAnc = SinglePodAnc()
    private var singlePodAncRestoreAttempts = 0
    private var conversationAwarenessActive = false
    var currentPodsInfo: AACPManager.Companion.AirPodsInformation? = null
    private data class PendingSetting(val value: Int, val timeout: Job)
    private val pendingSettings = mutableMapOf<String, PendingSetting>()
    private val failedSettings = mutableMapOf<String, Int>()
    private var pendingOffSelection = false
    private var manualStatusProbe: Job? = null
    private var pendingRename: String? = null
    private var renameTimeout: Job? = null
    private var conversationTimeout: Job? = null
    private var conversationRestoreJob: Job? = null
    private var headphoneRouteId: String? = null
    private var conversationRouteId: String? = null
    private var conversationMedia: ConversationMedia? = null
    private val conversationVolume = ConversationVolume(
        { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0 },
        { if (conversationRouteIsSelected()) audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) },
        { audioManager?.isMusicActive == true },
    )

    // Function toggle
    private var earDetection = true
    private var autoSwitchToSpeaker = true
    private var conversationPhoneVolume = true
    private var conversationPauseMedia = false
    private var lowBatterySettings = LowBatterySettings()
    private var headGestures = false
    private var headGestureMedia = false
    private var headGestureMediaScreenOffPause = false
    private var headGestureNod = 0
    private var headGestureShake = 1
    private var headGestureCalls: HeadGestureCalls? = null
    private var lastHeadTrackingService: Int? = null
    private var lastHeadTrackingSampleAt: Long = 0L
    private var headDescriptorProbeJob: Job? = null
    private var headServiceSwitchJob: Job? = null
    private val headTrackingStream = HeadTrackingStream { start ->
        val manager = aacpManager
        val service = manager?.headTrackingServiceId ?: 16
        val sent = manager?.sendDataPacket(if (start) manager.createAlternateStartHeadTrackingPacket(service)
            else manager.createAlternateStopHeadTrackingPacket(service)) == true
        if (sent && start) {
            lastHeadTrackingService = service
            lastHeadTrackingSampleAt = 0L
            if (manager != null && needsDynamicHeadTrackingService() && manager.headTrackingServiceId == null) {
                manager.sendSensorDescriptorsRequest()
                scheduleHeadTrackingDescriptorProbe(manager, SystemClock.elapsedRealtime())
            }
        }
        if (!sent) Log.w(TAG, "Head-tracking stream command was not sent")
        if (!sent && !start) recoverHeadTrackingStop()
        sent
    }
    private var headStopRetryJob: Job? = null
    private var headGestureRefreshJob: Job? = null
    private var diagnosticEventFlushJob: Job? = null
    private val pendingDiagnosticEvents = ArrayList<Bundle>()
    private var headPreviewWatchdog: Job? = null
    private val headPreview = HeadTrackingPreview(headTrackingStream) { snapshot ->
        HyperPodsBroadcasts.send(mContext, Intent(HyperPodsAction.ACTION_HEAD_TRACKING_SAMPLE).apply {
            putExtra("session", snapshot.session)
            putExtra("sequence", snapshot.sequence)
            putExtra("state", snapshot.state)
            putExtra("packets", snapshot.packets)
            putExtra("nods", snapshot.nods)
            putExtra("shakes", snapshot.shakes)
            putExtra("gesture", snapshot.gesture)
            snapshot.sample?.let {
                putExtra("pitch", it.pitch)
                putExtra("yaw", it.yaw)
                putExtra("calibrated", it.calibrated)
                putExtra("horizontal", it.horizontal)
                putExtra("vertical", it.vertical)
            }
        })
        if (!headPreviewActive(snapshot.state)) {
            headPreviewWatchdog?.cancel()
            headPreviewWatchdog = null
            scheduleHeadGestureRefresh()
        }
    }

    private fun scheduleHeadGestureRefresh() {
        if (headGestureRefreshJob?.isActive == true) return
        headGestureRefreshJob = CoroutineScope(Dispatchers.Default).launch {
            delay(50)
            synchronized(this@L2CAPController) {
                headGestureRefreshJob = null
                if (mContext != null) updateHeadGestures()
            }
        }
    }

    private fun headPreviewActive(state: String) = state in setOf("starting", "calibrating", "tracking")

    private fun recoverHeadTrackingStop() {
        if (headStopRetryJob?.isActive == true) return
        val manager = aacpManager ?: return
        val generation = sessionId
        headStopRetryJob = CoroutineScope(Dispatchers.Default).launch {
            repeat(3) {
                delay(1000)
                val finished = synchronized(this@L2CAPController) {
                    ensureActive()
                    if (sessionId != generation || aacpManager !== manager) true
                    else {
                        val stopped = headTrackingStream.retryStop()
                        headPreview.tick(SystemClock.elapsedRealtime())
                        stopped
                    }
                }
                if (finished) return@launch
            }
            failControlChannel(manager.socket, generation, "write_failed")
        }
    }

    private fun clearHeadTracking() {
        headPreview.stop("disconnected")
        headGestureRefreshJob?.cancel()
        headGestureRefreshJob = null
        headGestureCalls?.close()
        headGestureCalls = null
        headTrackingStream.reset()
        lastHeadTrackingService = null
        lastHeadTrackingSampleAt = 0L
        HeadTrackingCodec.reset()
        headPreview.tick(SystemClock.elapsedRealtime())
        headDescriptorProbeJob?.cancel()
        headDescriptorProbeJob = null
        headServiceSwitchJob?.cancel()
        headServiceSwitchJob = null
        headStopRetryJob?.cancel()
        headStopRetryJob = null
        headPreviewWatchdog?.cancel()
        headPreviewWatchdog = null
    }

    /** Newer H2 firmware can move devmotion6 to a service ID advertised over 0x0017. */
    private fun needsDynamicHeadTrackingService(): Boolean {
        val model = currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber) ?: return false
        return model is AirPodsMax2 || model is AirPods5 || model is AirPods5WCC || model is AirPodsPro3
    }

    private fun scheduleHeadTrackingDescriptorProbe(manager: AACPManager, startedAt: Long) {
        headDescriptorProbeJob?.cancel()
        headDescriptorProbeJob = CoroutineScope(Dispatchers.Default).launch {
            for (delayMs in listOf(500L, 1500L, 3000L)) {
                delay(delayMs)
                val stillNeeded = synchronized(this@L2CAPController) {
                    if (aacpManager !== manager || !headTrackingStream.active ||
                        manager.headTrackingServiceId != null || lastHeadTrackingSampleAt >= startedAt) {
                        false
                    } else true
                }
                if (!stillNeeded) return@launch
                runCatching { manager.sendSensorDescriptorsRequest() }
                    .onFailure { Log.w(TAG, "Unable to probe head-tracking descriptors", it) }
            }
        }
    }

    private fun switchHeadTrackingService(manager: AACPManager, old: Int?, new: Int): Boolean {
        val stopped = old == null || manager.sendDataPacket(manager.createAlternateStopHeadTrackingPacket(old))
        if (stopped && manager.sendDataPacket(manager.createAlternateStartHeadTrackingPacket(new))) {
            lastHeadTrackingService = new
            headServiceSwitchJob?.cancel()
            headServiceSwitchJob = null
            return true
        }
        Log.w(TAG, "Head-tracking service switch failed, retrying")
        scheduleHeadTrackingServiceSwitch(manager, old, new)
        return false
    }

    private fun scheduleHeadTrackingServiceSwitch(manager: AACPManager, old: Int?, new: Int) {
        headServiceSwitchJob?.cancel()
        headServiceSwitchJob = CoroutineScope(Dispatchers.Default).launch {
            for (delayMs in listOf(250L, 750L, 1500L)) {
                delay(delayMs)
                val done = synchronized(this@L2CAPController) {
                    if (aacpManager !== manager || !headTrackingStream.active ||
                        manager.headTrackingServiceId != new) return@launch
                    val stopped = old == null || manager.sendDataPacket(manager.createAlternateStopHeadTrackingPacket(old))
                    if (stopped && manager.sendDataPacket(manager.createAlternateStartHeadTrackingPacket(new))) {
                        lastHeadTrackingService = new
                        true
                    } else false
                }
                if (done) return@launch
            }
        }
    }

    private fun headTrackingSupported() = currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)
        ?.capabilities?.contains(Capability.HEAD_GESTURES) == true

    private fun headTrackingWorn() = earDetectionStateValid && ::currentEarDetectionParams.isInitialized &&
        (currentEarDetectionParams.left == EarDetectionStatus.IN_EAR || currentEarDetectionParams.right == EarDetectionStatus.IN_EAR)

    private fun phoneInCall() = runCatching {
        mContext?.getSystemService(TelephonyManager::class.java)?.callState?.let { it != TelephonyManager.CALL_STATE_IDLE } == true
    }.getOrDefault(false)

    private fun updateHeadGestures(previewActive: Boolean = headPreview.active) {
        val context = mContext ?: return
        val calls = headGestureCalls ?: HeadGestureCalls(context, this, headTrackingStream) { sendDiagnostics() }
            .also { headGestureCalls = it }
        calls.update(aacpManager, headGestures, headTrackingSupported(), headTrackingWorn(),
            headGestureMedia, headGestureNod, headGestureShake, previewActive, headGestureMediaScreenOffPause)
        if (!headTrackingWorn()) headPreview.stop("not_worn")
    }

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(p0: Context?, p1: Intent?) {
            val context = p0 ?: return
            val intent = p1 ?: return
            // Protected system broadcast; re-read state instead of trusting extras.
            if (intent.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) {
                synchronized(this@L2CAPController) {
                    if (phoneInCall()) {
                        pausedAudio = false
                        headPreview.stop("interrupted")
                        if (conversationMedia != null) resetConversationVolume()
                    }
                }
                return
            }
            val sender = if (intent.action == HyperPodsAction.ACTION_GET_PODS_MAC)
                HyperPodsBroadcasts.SYSTEM_UI else BuildConfig.APPLICATION_ID
            if (!HyperPodsBroadcasts.isTrusted(context, this, sender)) return
            if (intent.action == HyperPodsAction.ACTION_GET_PODS_MAC) {
                if (mContext == null || aacpManager == null) return
                Intent(HyperPodsAction.ACTION_PODS_MAC_RECEIVED).apply {
                    this.putExtra("mac", mDevice.address)
                    this.putExtra("request_id", intent.getStringExtra("request_id"))
                    this.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    HyperPodsBroadcasts.send(context, this, HyperPodsBroadcasts.SYSTEM_UI)
                    return
                }
            }
            handleUIEvent(intent)
        }
    }

    private fun changeUIAncStatus(status: Int) {
        if (status !in 1..4) {
            // ignore invalid param
            return
        }
        Intent(HyperPodsAction.ACTION_PODS_ANC_CHANGED).apply {
            this.putExtra("status", status)
            this.`package` = BuildConfig.APPLICATION_ID
            this.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            HyperPodsBroadcasts.send(mContext, this)
        }
    }

    private fun changeUIInEarStatus(status: EarDetectionParams) {
        Intent(HyperPodsAction.ACTION_EAR_DETECTION_STATUS_CHANGED).apply {
            this.putExtra("status", status)
            this.`package` = BuildConfig.APPLICATION_ID
            this.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            HyperPodsBroadcasts.send(mContext, this)
        }
    }

    private fun changeUIBatteryStatus(status: BatteryParams) {
        Intent(HyperPodsAction.ACTION_PODS_BATTERY_CHANGED).apply {
            this.putExtra("status", status)
            this.`package` = BuildConfig.APPLICATION_ID
            this.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            HyperPodsBroadcasts.send(mContext, this)
        }
    }

    private fun matchesQuickControlTarget(intent: Intent): Boolean =
        !intent.hasExtra(HyperPodsAction.EXTRA_CONTROL_ADDRESS) ||
            (intent.getStringExtra(HyperPodsAction.EXTRA_CONTROL_ADDRESS) == mDevice.address &&
                intent.getLongExtra(HyperPodsAction.EXTRA_CONTROL_SESSION, -1) == customEqConnectionId)

    @Synchronized
    fun handleUIEvent(intent: Intent) {
        if (mContext == null) return
        when (intent.action) {
            HyperPodsAction.ACTION_HEAD_TRACKING_COMMAND -> {
                val id = intent.getStringExtra("session") ?: return
                if (id.length !in 1..64) return
                val command = intent.getStringExtra("command") ?: return
                val at = SystemClock.elapsedRealtime()
                if (command == "start") {
                    updateHeadGestures(previewActive = true)
                    headPreviewWatchdog?.cancel()
                    headPreview.start(id, at, aacpManager != null, headTrackingSupported(), headTrackingWorn(), phoneInCall())
                    if (headPreview.active) headPreviewWatchdog = CoroutineScope(Dispatchers.Default).launch {
                        while (true) {
                            delay(1000)
                            synchronized(this@L2CAPController) {
                                ensureActive()
                                headPreview.tick(SystemClock.elapsedRealtime())
                            }
                        }
                    }
                    updateHeadGestures()
                } else {
                    headPreview.command(id, command, at)
                    updateHeadGestures()
                }
            }
            HyperPodsAction.ACTION_APP_SETTINGS_CHANGED -> {
                AppPreferences.decode(intent.getStringExtra(AppPreferences.EXTRA))?.let {
                    appSettingsRevision++
                    updateFeatureToggle(it)
                }
            }
            HyperPodsAction.ACTION_PODS_DIAGNOSTICS_REQUEST -> {
                flushDiagnosticEvents()
                sendDiagnostics(force = true)
            }
            HyperPodsAction.ACTION_PODS_UI_INIT -> {
                Log.i(TAG, "UI Init")

                if (earDetectionStateValid && ::currentEarDetectionParams.isInitialized)
                    changeUIInEarStatus(currentEarDetectionParams)

                if (batteryStateValid && ::currentBatteryParams.isInitialized)
                    changeUIBatteryStatus(currentBatteryParams)

                changeUIAncStatus(currentAnc)
                sendSettingsState(force = true)
                // Reopening the page also recovers settings missed during initial connection.
                aacpManager?.let { requestHeadsetStatus(it) }
                // A2DP may still be connected after control-channel exhaustion.
                // Keep the detail page and manual-recovery action accessible.
                sendConnectedStatus()
                sendDiagnostics(force = true)
            }
            HyperPodsAction.ACTION_PODS_STATUS_RETRY -> {
                recoveryProbePending = false
                val forceReconnect = recoveryState == "failed"
                if (forceReconnect) finishControlRecovery()
                if (!forceReconnect && connectionState == "connected" && aacpManager != null && initialStatusReady()) {
                    beginControlRecovery()
                    initialStatusRetries++
                    recordEvent("sync", "request")
                    val manager = aacpManager!!
                    val packetCount = manager.receivedPacketCount
                    val generation = sessionId
                    lastStatusFailure = if (requestHeadsetStatus(manager)) "" else "write_failed"
                    manualStatusProbe?.cancel()
                    manualStatusProbe = CoroutineScope(Dispatchers.Default).launch {
                        delay(3000)
                        failControlChannel(manager.socket, generation, "manual_probe_no_reply") {
                            aacpManager === manager && connectionState == "connected" &&
                                audioConnectionState == BluetoothProfile.STATE_CONNECTED &&
                                manager.receivedPacketCount == packetCount
                        }
                    }
                } else {
                    // A silent connected socket cannot be repaired by another identical write.
                    val previous = socket
                    connectionJob?.cancel()
                    connectionJob = null
                    socket = null
                    if (previous != null) CoroutineScope(Dispatchers.IO).launch { runCatching { previous.close() } }
                    connectPod(mContext!!, mDevice)
                    beginControlRecovery()
                }
                sendDiagnostics()
            }
            HyperPodsAction.ACTION_ANC_SELECT -> {
                if (!matchesQuickControlTarget(intent)) return
                val status = intent.getIntExtra("status", 0)
                setANCMode(status)
            }
            HyperPodsAction.ACTION_PODS_RENAME -> {
                if (recoveryState.isNotEmpty()) {
                    sendSettingResult(PodsSettings.RENAME, false, status = "interrupted")
                    return
                }
                val name = intent.getStringExtra("name")?.trim() ?: return
                if (name.isEmpty() || '\u0000' in name || name.toByteArray().size > 255 || pendingRename != null) return
                findHeadphoneRoute(routes) // Capture stable identity before the display name changes.
                if (aacpManager?.sendRename(name) != true) {
                    sendSettingResult(PodsSettings.RENAME, false, status = "write_failed")
                    return
                }
                pendingRename = name
                sendSettingResult(PodsSettings.RENAME, false, pending = true)
                val generation = sessionId
                renameTimeout = CoroutineScope(Dispatchers.Default).launch {
                    delay(6000)
                    synchronized(this@L2CAPController) {
                        ensureActive()
                        if (sessionId == generation && pendingRename == name) {
                            pendingRename = null
                            sendSettingResult(PodsSettings.RENAME, false)
                        }
                    }
                }
                aacpManager?.sendNotificationRequest()
            }

            HyperPodsAction.ACTION_EAR_DETECTION_SWITCH_CHANGED -> {
                updateEarDetectionSettings(
                    intent.getBooleanExtra("ear_detection", true),
                    intent.getBooleanExtra("disconnect_audio", true)
                )
            }
            HyperPodsAction.ACTION_PODS_SETTINGS_CHANGED -> {
                intent.getStringExtra("key")?.let {
                    if (it == HyperPodsPrefsKey.EAR_DETECTION || it == HyperPodsPrefsKey.EAR_DETECTION_SWITCH_SPEAKER) {
                        if (intent.hasExtra("ear_detection") && intent.hasExtra("switch_speaker")) {
                            updateEarDetectionSettings(intent.getBooleanExtra("ear_detection", true),
                                intent.getBooleanExtra("switch_speaker", true))
                        }
                    } else if (it == HyperPodsPrefsKey.CONVERSATION_PHONE_VOLUME && intent.hasExtra("enabled")) {
                        updateConversationPhoneVolume(intent.getBooleanExtra("enabled", true))
                    } else if (it == HyperPodsPrefsKey.CONVERSATION_PAUSE_MEDIA && intent.hasExtra("enabled")) {
                        updateConversationPauseMedia(intent.getBooleanExtra("enabled", false))
                    } else if (it == HyperPodsPrefsKey.LOW_BATTERY_EARS) {
                        intent.getParcelableExtra("lowBatterySettings", LowBatterySettings::class.java)?.takeIf { it.valid }?.let { settings ->
                            lowBatterySettings = settings
                            if (::currentBatteryParams.isInitialized)
                                MiuiStrongToastUtil.showPodsNotificationByMiuiBt(mContext, currentBatteryParams, mDevice, lowBatterySettings,
                                    modelNumber = currentPodsInfo?.modelNumber)
                        }
                    } else if (it == PodsSettings.CUSTOM_EQ) {
                        // A queued edit from a previous connection must never change the new headset.
                        if (recoveryState.isNotEmpty()) {
                            sendSettingResult(PodsSettings.CUSTOM_EQ, false, status = "interrupted")
                            return
                        }
                        if (!intent.hasExtra("session") || intent.getLongExtra("session", -1) != customEqConnectionId) return
                        val eq = intent.getParcelableExtra("custom_eq", CustomEq::class.java)
                        val manager = aacpManager
                        val model = currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)
                        if (eq == null || !CustomEq.available(model, currentPodsInfo?.version3.orEmpty(), manager?.customEq != null)) {
                            sendSettingResult(PodsSettings.CUSTOM_EQ, false, status = "invalid")
                            return
                        }
                        val written = manager?.sendCustomEq(eq) == true
                        sendSettingResult(PodsSettings.CUSTOM_EQ, written, status = if (written) "sent" else "write_failed")
                    } else if (intent.hasExtra("value") && matchesQuickControlTarget(intent)) {
                        sendSetting(it, intent.getIntExtra("value", -1))
                    }
                }
            }
        }
    }

    private fun sendConnectedStatus() {
        Intent(HyperPodsAction.ACTION_PODS_CONNECTED).apply {
            putExtra(HyperPodsAction.EXTRA_CONTROL_ADDRESS, mDevice.address)
            putExtra("device_info", currentPodsInfo)
            putExtra("device_name", mDevice.alias ?: mDevice.name)
            HyperPodsBroadcasts.send(mContext, this)
        }
        sendSettingsState()
    }

    // Listening toggles also include optimistic local writes; all other values require a report.
    private fun confirmedSettings(): Map<String, Int> = aacpManager?.controlCommandStatusList
        ?.mapNotNull { status -> PodsSettings.keyFor(status.identifier.value)?.let { key ->
            status.value.firstOrNull()?.let { it.toInt() and 0xff }
                ?.takeIf { PodsSettings.knownValue(key, it) }?.let { key to it }
        } }?.toMap().orEmpty()

    private fun sendSettingsState(force: Boolean = false) {
        val values = confirmedSettings()
        val pending = (pendingSettings.keys + listOfNotNull(pendingRename?.let { PodsSettings.RENAME },
            PodsSettings.NOISE_MODE.takeIf { pendingOffSelection })).toSet()
        val eq = CustomEqState(aacpManager?.customEq, aacpManager?.customEqUnconfirmed == true,
            aacpManager?.customEqRevision ?: 0, customEqConnectionId)
        val unconfirmed = PodsSettings.identifiers.filterValues { aacpManager?.isAwaitingReport(it) == true }.keys.toSet() +
            listOfNotNull(PodsSettings.CUSTOM_EQ.takeIf { eq.unconfirmed })
        val state = Triple(values, pending, unconfirmed) to eq
        if (!force && lastSettingsState == state) {
            sendDiagnostics()
            return
        }
        lastSettingsState = state
        Intent(HyperPodsAction.ACTION_PODS_SETTINGS_STATE).apply {
            putExtra("settings", Bundle().apply { values.forEach { (key, value) -> putInt(key, value) } })
            putStringArrayListExtra("pending", ArrayList(pending))
            putStringArrayListExtra("unconfirmed", ArrayList(unconfirmed))
            putExtra("custom_eq_state", eq)
            HyperPodsBroadcasts.send(mContext, this)
        }
        sendDiagnostics()
    }

    private fun diagnosticsSnapshot(): Bundle = Bundle().apply {
        putString("connection", connectionState)
        putString("recovery", recoveryState)
        putInt("audio", audioConnectionState)
        putString("stage", aacpManager?.initializationStage?.name ?: "NONE")
        putInt("received", aacpManager?.receivedPacketCount ?: 0)
        putInt("retries", initialStatusRetries)
        putBoolean("battery", batteryStateValid && !AirPodsNotifications.BatteryNotification.needsRefresh)
        putBoolean("wear", earDetectionStateValid)
        putBoolean("information", currentPodsInfo != null)
        putBoolean("ready", recoveryState.isEmpty() && connectionState == "connected" && initialStatusReady())
        putInt("missing_settings", if (currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber) == null)
            -1 else missingSettings().size)
        putStringArrayList("missing_setting_keys", ArrayList(missingSettings()))
        putStringArrayList("unconfirmed_settings", ArrayList(PodsSettings.identifiers.filterValues {
            aacpManager?.isAwaitingReport(it) == true
        }.keys + pendingSettings.keys + listOfNotNull(PodsSettings.CUSTOM_EQ.takeIf { aacpManager?.customEqUnconfirmed == true })))
        putInt("noise_mode_reported", aacpManager?.reportedControlValue(
            AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE) ?: 0)
        putInt("single_anc_reported", aacpManager?.reportedControlValue(
            AACPManager.Companion.ControlCommandIdentifiers.ONE_BUD_ANC_MODE) ?: 0)
        putInt("single_anc_requested", if (aacpManager?.isAwaitingReport(
            AACPManager.Companion.ControlCommandIdentifiers.ONE_BUD_ANC_MODE) == true)
            confirmedSettings()[HyperPodsPrefsKey.SINGLE_POD_ANC] ?: 0 else 0)
        putInt("single_anc_recoveries", singlePodAncRestoreAttempts)
        putString("failure", lastStatusFailure)
        putLong("last_packet_at", aacpManager?.lastPacketAt ?: 0)
        putLong("battery_at", aacpManager?.batteryReceivedAt ?: 0)
        putLong("wear_at", aacpManager?.wearReceivedAt ?: 0)
        putLong("information_at", aacpManager?.informationReceivedAt ?: 0)
        putLong("settings_at", aacpManager?.settingsReceivedAt ?: 0)
        putLong("left_battery_at", AirPodsNotifications.BatteryNotification.lastValidReportAt(BatteryComponent.LEFT))
        putLong("right_battery_at", AirPodsNotifications.BatteryNotification.lastValidReportAt(BatteryComponent.RIGHT))
        putLong("case_battery_at", AirPodsNotifications.BatteryNotification.lastValidReportAt(BatteryComponent.CASE))
        putLong("wear_report_at", AirPodsNotifications.EarDetection.reportedAt)
        putInt("primary_component", AirPodsNotifications.BatteryNotification.primaryComponent ?: 0)
        putString("setting_key", lastSettingKey)
        putString("setting_status", lastSettingStatus)
        putString("head_gestures", headGestureCalls?.state ?: if (headGestures) "disconnected" else "disabled")
    }

    private fun sendDiagnostics(force: Boolean = false) {
        val snapshot = diagnosticsSnapshot()
        val state = if (snapshot.getBoolean("ready")) "ready" else connectionState
        if (mContext != null && state != lastTimelineState) {
            recordEvent("connection", state)
            lastTimelineState = state
        }
        val stage = snapshot.getString("stage").orEmpty()
        if (mContext != null && stage != lastTimelineStage) {
            recordEvent("sync", stage)
            lastTimelineStage = stage
        }
        val previous = lastDiagnostics
        @Suppress("DEPRECATION")
        val unchanged = previous != null && snapshot.keySet().orEmpty().all { snapshot.get(it) == previous.get(it) }
        if (!force && unchanged) return
        lastDiagnostics = snapshot
        Intent(HyperPodsAction.ACTION_PODS_DIAGNOSTICS).apply {
            putExtra("diagnostics", snapshot)
            HyperPodsBroadcasts.send(mContext, this)
        }
        if (lastStatusFailure.isEmpty()) lastRecordedFailure = ""
        else if (lastStatusFailure != lastRecordedFailure) {
            lastRecordedFailure = lastStatusFailure
            recordFailure(snapshot, lastStatusFailure)
        }
    }

    private fun recordFailure(snapshot: Bundle, failure: String) {
        if (failure !in DiagnosticsHistory.failureCodes) return
        recordEvent("failure", failure)
        val record = Bundle(snapshot).apply {
            putString("failure", failure)
            putLong("recorded_at", System.currentTimeMillis())
        }
        Intent(HyperPodsAction.ACTION_PODS_DIAGNOSTICS_RECORD).apply {
            setClassName(BuildConfig.APPLICATION_ID, DiagnosticsHistory::class.java.name)
            putExtra("diagnostics", record)
            HyperPodsBroadcasts.send(mContext, this)
        }
    }

    private fun recordEvent(kind: String, detail: String, setting: String = "", context: Context? = mContext) {
        val event = DiagnosticEvents.create(System.currentTimeMillis(), kind, detail, setting) ?: return
        if (context == null) return
        val payload = Bundle().apply {
            putLong("at", event.at)
            putString("kind", event.kind)
            putString("detail", event.detail)
            putString("setting", event.setting)
        }
        synchronized(this) {
            pendingDiagnosticEvents += payload
            if (diagnosticEventFlushJob?.isActive != true) {
                diagnosticEventFlushJob = CoroutineScope(Dispatchers.Default).launch {
                    delay(2000)
                    synchronized(this@L2CAPController) {
                        diagnosticEventFlushJob = null
                        flushDiagnosticEvents()
                    }
                }
            }
        }
    }

    private fun flushDiagnosticEvents() {
        if (pendingDiagnosticEvents.isEmpty()) return
        val events = ArrayList(pendingDiagnosticEvents)
        pendingDiagnosticEvents.clear()
        val context = mContext ?: return
        Intent(HyperPodsAction.ACTION_PODS_DIAGNOSTICS_EVENT).apply {
            setClassName(BuildConfig.APPLICATION_ID, DiagnosticsHistory::class.java.name)
            putParcelableArrayListExtra("events", events)
            runCatching { HyperPodsBroadcasts.send(context, this) }
                .onFailure { Log.w(TAG, "Unable to flush diagnostic events", it) }
        }
    }

    private fun sendSettingResult(key: String, success: Boolean, pending: Boolean = false,
        status: String = if (pending) "sent" else if (success) "confirmed" else "timeout") {
        if (key == PodsSettings.NOISE_MODE && !success && !pending) singlePodAnc.requestFailed()
        val continueOff = key == HyperPodsPrefsKey.ALLOW_OFF_OPTION && pendingOffSelection && !pending
        lastSettingKey = key
        lastSettingStatus = status
        recordEvent("setting", status, key)
        Intent(HyperPodsAction.ACTION_PODS_SETTING_RESULT).apply {
            putExtra("key", key)
            putExtra("success", success)
            putExtra("pending", pending)
            putExtra("status", status)
            HyperPodsBroadcasts.send(mContext, this)
        }
        sendSettingsState()
        if (status == "write_failed" || status == "timeout")
            recordFailure(diagnosticsSnapshot(), if (status == "write_failed") "setting_write_failed" else "setting_timeout")
        // Publish the prerequisite first, so the following mode command remains the latest operation.
        if (continueOff) {
            pendingOffSelection = false
            if (success) sendSetting(PodsSettings.NOISE_MODE, 1, offOptionSent = true)
            else sendSettingResult(PodsSettings.NOISE_MODE, false, status = status)
        }
    }

    @Synchronized
    private fun sendSetting(key: String, value: Int, offOptionSent: Boolean = false) {
        if (recoveryState.isNotEmpty()) {
            sendSettingResult(key, false, status = "interrupted")
            return
        }
        val model = currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)
        // Only this explicit Off transaction may proceed after the writer accepts the prerequisite.
        // A stale permission echo must not prevent trying Off; the mode itself still needs a real report.
        val values = if (offOptionSent && key == PodsSettings.NOISE_MODE && value == 1)
            confirmedSettings() + (HyperPodsPrefsKey.ALLOW_OFF_OPTION to 1) else confirmedSettings()
        if (!PodsSettings.validValue(key, value, model, values) || pendingSettings.containsKey(key)) {
            failedSettings[key] = value
            sendSettingResult(key, false, status = "invalid")
            return
        }
        val identifier = PodsSettings.identifiers[key] ?: return
        val manager = aacpManager ?: run {
            failedSettings[key] = value
            sendSettingResult(key, false, status = "write_failed")
            return
        }
        // During case opening the last wear report can still say both buds are
        // in the case. A quiet control channel alone is not a reliable failure
        // signal in that state; allow the command to time out without reopening it.
        val bothReportedInCase = earDetectionStateValid && ::currentEarDetectionParams.isInitialized &&
            isInCaseStatus(currentEarDetectionParams.left) && isInCaseStatus(currentEarDetectionParams.right)
        val modePacketCount = manager.receivedPacketCount.takeIf {
            key == PodsSettings.NOISE_MODE && !bothReportedInCase && !singlePodAnc.restoring &&
                values[PodsSettings.NOISE_MODE]?.let { reported -> reported != value } == true
        }
        val written = if (key == HyperPodsPrefsKey.CHIME_VOLUME) {
            // Change only the volume; retain the second configuration byte from the headset.
            val second = manager.getControlCommandStatus(identifier)?.value?.getOrNull(1) ?: run {
                failedSettings[key] = value
                sendSettingResult(key, false, status = "invalid")
                return
            }
            manager.sendControlCommand(identifier.value, byteArrayOf(value.toByte(), second))
        } else manager.sendControlCommand(identifier.value, value)
        if (!written) {
            failedSettings[key] = value
            sendSettingResult(key, false, status = "write_failed")
            return
        }
        if (key == HyperPodsPrefsKey.SINGLE_POD_ANC && value != 1) cancelSinglePodAncRestore()
        failedSettings.remove(key)
        if (key in PodsSettings.optimistic) {
            // Follow LibrePods: publish the local value without awaiting an echo.
            if (key == HyperPodsPrefsKey.CONVERSATION_AWARENESS && value != 1) {
                conversationAwarenessActive = false
                resetConversationVolume()
            }
            sendSettingResult(key, true, status = "sent")
            return
        }
        // Other settings still require a matching headset report.
        val generation = sessionId
        val timeout = CoroutineScope(Dispatchers.Default).launch {
            delay(3000)
            // A different listening mode normally reports back. Probe once if the
            // entire channel has gone quiet, and keep accepting late confirmations.
            val probed = synchronized(this@L2CAPController) {
                ensureActive()
                if (modePacketCount != null && sessionId == generation && aacpManager === manager &&
                    connectionState == "connected" && audioConnectionState == BluetoothProfile.STATE_CONNECTED &&
                    manager.receivedPacketCount == modePacketCount && manager.sendNotificationRequest()) {
                    initialStatusRetries++
                    recordEvent("sync", "request")
                    sendDiagnostics()
                    true
                } else false
            }
            if (probed) delay(2000)
            synchronized(this@L2CAPController) {
                ensureActive()
                if (sessionId != generation) return@launch
                val expired = pendingSettings.remove(key) ?: return@launch
                failedSettings[key] = expired.value
                sendSettingResult(key, false)
            }
            if (probed) failControlChannel(manager.socket, generation, "control_no_reply") {
                aacpManager === manager && connectionState == "connected" &&
                    audioConnectionState == BluetoothProfile.STATE_CONNECTED && manager.receivedPacketCount == modePacketCount
            }
        }
        pendingSettings[key] = PendingSetting(value, timeout)
        sendSettingResult(key, false, pending = true)
    }

    @Synchronized
    private fun handleEarDetectionPacket(packet: ByteArray) {
        if (!AirPodsNotifications.EarDetection.setStatus(packet)) return
        val status = AirPodsNotifications.EarDetection.getLeftRightStatus(
            AirPodsNotifications.BatteryNotification.primaryComponent)
        if (status == null) {
            aacpManager?.sendNotificationRequest()
            return
        }
        handleInEarStatusChanged(status)
    }

    @Synchronized
    private fun handleInEarStatusChanged(status: List<Byte>) {
        if (status.size != 2 || status.any { it.toInt() !in 0..3 }) return
        if (earDetectionStateValid && ::currentEarDetectionParams.isInitialized) {
            if (currentEarDetectionParams.left == status[0] && currentEarDetectionParams.right == status[1]) {
                Log.d(TAG, "receive same in ear status, ignored")
                return
            }
            if (conversationMedia != null) {
                val singleBody = isSingleBody()
                val wasWorn = currentEarDetectionParams.left == EarDetectionStatus.IN_EAR ||
                    currentEarDetectionParams.right == EarDetectionStatus.IN_EAR
                val nowWorn = status[0] == EarDetectionStatus.IN_EAR || status[1] == EarDetectionStatus.IN_EAR
                val ended = if (singleBody) wasWorn && !nowWorn
                else (currentEarDetectionParams.left == EarDetectionStatus.IN_EAR && status[0] != EarDetectionStatus.IN_EAR ||
                    currentEarDetectionParams.right == EarDetectionStatus.IN_EAR && status[1] != EarDetectionStatus.IN_EAR)
                if (ended) resetConversationVolume()
            }
        }
        val worn = status.count { it == EarDetectionStatus.IN_EAR }
        if (worn != 1) cancelSinglePodAncRestore()
        val restoreAnc = singlePodAnc.onWear(worn,
            singlePodAncEnabled(), SystemClock.elapsedRealtime())
        currentEarDetectionParams = EarDetectionParams(status[0], status[1])
        recordEvent("wear", "${status[0]},${status[1]}")
        earDetectionStateValid = true
        if (!batteryStateValid || AirPodsNotifications.BatteryNotification.needsRefresh)
            aacpManager?.sendNotificationRequest()
        routeRetryCount = 0
        changeUIInEarStatus(currentEarDetectionParams)

        if (batteryStateValid && ::currentBatteryParams.isInitialized) {
            val updatedBattery = batteryWithWear(currentBatteryParams)
            if (updatedBattery != currentBatteryParams) {
                currentBatteryParams = updatedBattery
                MiuiStrongToastUtil.showPodsNotificationByMiuiBt(mContext, updatedBattery, mDevice, lowBatterySettings,
                    modelNumber = currentPodsInfo?.modelNumber)
                changeUIBatteryStatus(updatedBattery)
            }
        }

        updateHeadGestures()
        updateAudioForEarState()
        if (restoreAnc) restoreSinglePodAnc()
    }

    private fun singlePodAncEnabled(): Boolean =
        !conversationAwarenessActive &&
            currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber) is AirPods5WCC &&
            confirmedSettings()[HyperPodsPrefsKey.SINGLE_POD_ANC] == 1

    private fun cancelSinglePodAncRestore() {
        val pending = if (singlePodAnc.restoring && pendingSettings[PodsSettings.NOISE_MODE]?.value == 2)
            pendingSettings.remove(PodsSettings.NOISE_MODE) else null
        pending?.timeout?.cancel()
        singlePodAnc.cancel()
        if (pending != null) sendSettingsState()
    }

    private fun restoreSinglePodAnc() {
        val pendingMode = pendingSettings[PodsSettings.NOISE_MODE]
        if (!singlePodAncEnabled() || pendingMode != null && pendingMode.value != 2) {
            cancelSinglePodAncRestore()
            return
        }
        val manager = aacpManager ?: return
        singlePodAncRestoreAttempts++
        if (!manager.sendControlCommand(AACPManager.Companion.ControlCommandIdentifiers.ONE_BUD_ANC_MODE.value, 1)) {
            cancelSinglePodAncRestore()
            sendSettingResult(HyperPodsPrefsKey.SINGLE_POD_ANC, false, status = "write_failed")
            return
        }
        pendingSettings.remove(PodsSettings.NOISE_MODE)?.timeout?.cancel()
        sendSetting(PodsSettings.NOISE_MODE, 2)
    }

    // Called under the controller lock, also used when either setting changes.
    private fun updateAudioForEarState() {
        if (!earDetection) {
            pausedAudio = false
            restoreHeadphoneRoute()
            return
        }
        if (!autoSwitchToSpeaker) restoreHeadphoneRoute()
        if (!earDetectionStateValid || mContext == null) return

        val status = listOf(currentEarDetectionParams.left, currentEarDetectionParams.right)
        val leftInEar = status[0] == EarDetectionStatus.IN_EAR
        val rightInEar = status[1] == EarDetectionStatus.IN_EAR
        val inEar = isReadyToPlay()

        Log.d(TAG, "handleInEarStatusChanged left $leftInEar right $rightInEar res $inEar")

        val audioIsPlaying = audioManager?.isMusicActive == true
        // Remember pauses made by us even when both earbuds are removed.
        val usingThisHeadset = ::mediaRouter.isInitialized &&
            findHeadphoneRoute(mediaRouter.systemController.selectedRoutes) != null
        if (!inEar && audioIsPlaying && usingThisHeadset && !pausedAudio) {
            MediaControl.sendPause()
            pausedAudio = true
        }

        if (autoSwitchToSpeaker && !leftInEar && !rightInEar) {
            scheduleSpeakerRoute()
        } else {
            restoreHeadphoneRoute()
        }

        if (inEar) resumePausedAudio()
    }

    private fun isSingleBody(): Boolean =
        AirPodsNotifications.BatteryNotification.isSingleBattery ||
            currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)?.isOverEar == true

    private fun isReadyToPlay(): Boolean {
        val left = currentEarDetectionParams.left
        val right = currentEarDetectionParams.right
        // A single-body headset (AirPods Max) is worn as one unit: either cup
        // sensor reporting "in ear" is enough.
        if (AirPodsNotifications.BatteryNotification.isSingleBattery ||
            currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)?.isOverEar == true) {
            return left == EarDetectionStatus.IN_EAR || right == EarDetectionStatus.IN_EAR
        }
        return if (isInCaseStatus(left) || isInCaseStatus(right)) {
            left == EarDetectionStatus.IN_EAR || right == EarDetectionStatus.IN_EAR
        } else {
            left == EarDetectionStatus.IN_EAR && right == EarDetectionStatus.IN_EAR
        }
    }

    @Synchronized
    private fun resumePausedAudio() {
        if (!pausedAudio || !earDetection || !earDetectionStateValid || mContext == null) return
        // A ringing/cellular/VoIP call relinquishes ear-removal pause ownership.
        // Ending the call must not replay a deferred global Play command either.
        if (phoneInCall() || audioManager?.mode != AudioManager.MODE_NORMAL) {
            pausedAudio = false
            return
        }
        if (conversationPauseMedia && conversationAwarenessActive &&
            confirmedSettings()[HyperPodsPrefsKey.CONVERSATION_AWARENESS] == 1) return
        if (!isReadyToPlay()) return
        // transferTo is asynchronous: do not resume onto the phone speaker while
        // waiting for the selected route to become this headset again.
        val selected = mediaRouter.systemController.selectedRoutes
        val headset = findHeadphoneRoute(selected + routes) ?: return
        if (selected.none { it.id == headset.id }) return
        if (audioManager?.isMusicActive != true) MediaControl.sendPlay()
        pausedAudio = false
    }

    private fun wantsHeadphoneRoute(): Boolean = !earDetection || !autoSwitchToSpeaker ||
        (earDetectionStateValid && (currentEarDetectionParams.left == EarDetectionStatus.IN_EAR ||
            currentEarDetectionParams.right == EarDetectionStatus.IN_EAR))

    @Synchronized
    private fun handleAudioRouteChanged() {
        if (mContext == null) return
        if (conversationRouteId != null && !conversationRouteIsSelected()) resetConversationVolume()
        val selected = mediaRouter.systemController.selectedRoutes
        pendingAudioRoute?.let { pending ->
            if (selected.any { it.id == pending.id }) {
                routeTransferTimeout?.cancel()
                routeTransferTimeout = null
                pendingAudioRoute = null
                routeRetryCount = 0
                routeRetryJob?.cancel()
                routeRetryJob = null
                if (pending.type == MediaRoute2Info.TYPE_BLUETOOTH_A2DP) switchedToSpeaker = false
            }
        }
        if (wantsHeadphoneRoute()) restoreHeadphoneRoute()
        else if (earDetectionStateValid && pendingAudioRoute == null) scheduleSpeakerRoute()
        resumePausedAudio()
    }

    @Synchronized
    private fun handleAudioRouteFailure(route: MediaRoute2Info) {
        if (mContext == null || pendingAudioRoute?.id != route.id) return
        routeTransferTimeout?.cancel()
        routeTransferTimeout = null
        pendingAudioRoute = null
        Log.w(TAG, "Audio route transfer failed (type ${route.type})")
        if (route.type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER) {
            switchedToSpeaker = false
            resumePausedAudio()
        } else if (wantsHeadphoneRoute() && routeRetryCount < 2) {
            val thisSession = audioSessionId
            val waitMs = 500L * ++routeRetryCount
            routeRetryJob?.cancel()
            routeRetryJob = CoroutineScope(Dispatchers.Default).launch {
                delay(waitMs)
                runAudioRouteTask {
                    synchronized(this@L2CAPController) {
                        ensureActive()
                        if (audioSessionId == thisSession && wantsHeadphoneRoute()) restoreHeadphoneRoute()
                    }
                }
            }
        } else {
            routeRetryCount = 3
        }
    }

    private fun requestAudioRoute(route: MediaRoute2Info) {
        if (pendingAudioRoute != null) return
        pendingAudioRoute = route
        val generation = audioSessionId
        routeTransferTimeout = CoroutineScope(Dispatchers.Default).launch {
            delay(3000)
            runAudioRouteTask {
                synchronized(this@L2CAPController) {
                    ensureActive()
                    if (audioSessionId == generation && pendingAudioRoute?.id == route.id) handleAudioRouteFailure(route)
                }
            }
        }
        try {
            mediaRouter.transferTo(route)
        } catch (_: RuntimeException) {
            handleAudioRouteFailure(route)
        }
    }

    @OptIn(ExperimentalStdlibApi::class)
    @Synchronized
    fun handleBatteryChanged(packet: ByteArray) {
        val primary = AirPodsNotifications.BatteryNotification.primaryComponent
        if (primary != null && primary != lastPrimaryComponent) {
            recordEvent("role", if (primary == BatteryComponent.LEFT) "left" else "right")
            lastPrimaryComponent = primary
        }
        // Apply an earlier wear report, or remap it if the primary ear changed.
        AirPodsNotifications.EarDetection.getLeftRightStatus(
            AirPodsNotifications.BatteryNotification.primaryComponent)?.let(::handleInEarStatusChanged)
        val batteries = AirPodsNotifications.BatteryNotification.getBattery()
        val left = PodBatteryParams(
            batteries[0].level,
            batteries[0].status == BatteryStatus.CHARGING,
            batteries[0].isAvailable,
            batteries[0].status,
        )
        val right = PodBatteryParams(
            batteries[1].level,
            batteries[1].status == BatteryStatus.CHARGING,
            batteries[1].isAvailable,
            batteries[1].status,
        )
        val case = PodBatteryParams(
            batteries[2].level,
            batteries[2].status == BatteryStatus.CHARGING,
            batteries[2].isAvailable,
            batteries[2].status
        )
        if (BuildConfig.DEBUG) {
            Log.v(
                TAG,
                "batt left ${left.battery} right ${right.battery} case ${case.battery} packet ${
                    packet.toHexString(
                        HexFormat.UpperCase
                    )
                }"
            )
        }

        val shouldShowToast = !mShowedConnectedToast || (lastCaseConnected != case.isConnected && !lastCaseConnected)
        val single = AirPodsNotifications.BatteryNotification.isSingleBattery ||
            currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)?.isOverEar == true
        val batteryParams = batteryWithWear(BatteryParams(left, right, case, single))
        currentBatteryParams = batteryParams
        batteryStateValid = left.isConnected || right.isConnected

        // allow show toast again when case status from disconnected to active, it means pods put in the case again
        // The transient animation must never block the persistent settings entry
        // or usable battery data. A genuine 0% is also a valid reading.
        if (shouldShowToast && batteryStateValid) {
            MiuiStrongToastUtil.showPodsBatteryToastByMiuiBt(mContext, batteryParams)
            mShowedConnectedToast = true
        }
        lastCaseConnected = case.isConnected
        // Only records from this packet may trigger/rearm a reminder, never other cached components.
        val fresh = if (AirPodsNotifications.BatteryNotification.isBatteryData(packet)) {
            // The headset component (0x01) has no left/right slot; map it to LEFT.
            if (single) intArrayOf(BatteryComponent.LEFT)
            else (7 until packet.size step 5).map { packet[it].toInt() and 0xff }.toIntArray()
        } else intArrayOf()
        MiuiStrongToastUtil.showPodsNotificationByMiuiBt(mContext, batteryParams, mDevice, lowBatterySettings, fresh,
            modelNumber = currentPodsInfo?.modelNumber)
        changeUIBatteryStatus(batteryParams)

        lastTempBatt = if (left.isConnected && right.isConnected)
                minOf(left.battery, right.battery)
            else if (left.isConnected)
                left.battery
            else if (right.isConnected)
                right.battery
            else SystemApisUtils.BATTERY_LEVEL_UNKNOWN

        setRegularBatteryLevel(lastTempBatt)
    }

    private fun isInCaseStatus(status: Byte): Boolean {
        return status == EarDetectionStatus.IN_CASE || status == 0x3.toByte()
    }

    private fun batteryWithWear(params: BatteryParams): BatteryParams {
        if (!earDetectionStateValid || !::currentEarDetectionParams.isInitialized) return params
        val single = AirPodsNotifications.BatteryNotification.isSingleBattery ||
            currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)?.isOverEar == true
        fun update(battery: PodBatteryParams?, wear: Byte): PodBatteryParams? {
            // Over-ear headphones have no charging case; their charging state
            // comes directly from the headset report.
            val inCase = !single && isInCaseStatus(wear)
            return battery?.copy(isInCase = inCase,
                isCharging = if (single) battery.rawStatus == BatteryStatus.CHARGING
                    else inCase && battery.rawStatus == BatteryStatus.CHARGING)
        }
        return params.copy(left = update(params.left, currentEarDetectionParams.left),
            right = update(params.right, currentEarDetectionParams.right))
    }

    @OptIn(ExperimentalStdlibApi::class)
    @Synchronized
    fun handleAirPodsPacket(packet: ByteArray) {
        if (AirPodsNotifications.EarDetection.isEarDetectionData(packet)) {
            handleEarDetectionPacket(packet)
        } else if (AirPodsNotifications.ANC.isANCData(packet)) {
            AirPodsNotifications.ANC.setStatus(packet)
            currentAnc = AirPodsNotifications.ANC.status
            changeUIAncStatus(currentAnc)
        } else if (AirPodsNotifications.BatteryNotification.isBatteryData(packet)) {
            AirPodsNotifications.BatteryNotification.setBattery(packet)
            handleBatteryChanged(packet)
        } else if (AirPodsNotifications.ConversationalAwarenessNotification.isConversationalAwarenessData(packet)) {
            AirPodsNotifications.ConversationalAwarenessNotification.setData(packet)
        } else {
            if (BuildConfig.DEBUG) {
                Log.v(
                    TAG,
                    "Unknown AirPods Packet Received: ${packet.toHexString(HexFormat.UpperCase)}"
                )
            }
        }

    }

    private fun applyInitialPolicy(expectedSession: Long, expectedRevision: Long, settings: AppPreferences.Snapshot?) {
        if (sessionId == expectedSession && appSettingsRevision == expectedRevision && settings != null)
            updateFeatureToggle(settings)
    }

    @Synchronized
    private fun updateFeatureToggle(settings: AppPreferences.Snapshot) {
        // A full snapshot must not replay unrelated audio or notification side effects.
        if (earDetection != settings.earDetection || autoSwitchToSpeaker != settings.switchSpeaker)
            updateEarDetectionSettings(settings.earDetection, settings.switchSpeaker)
        if (conversationPhoneVolume != settings.conversationVolume)
            updateConversationPhoneVolume(settings.conversationVolume)
        if (conversationPauseMedia != settings.conversationPauseMedia)
            updateConversationPauseMedia(settings.conversationPauseMedia)
        val remindersChanged = lowBatterySettings != settings.lowBattery
        lowBatterySettings = settings.lowBattery
        if (headGestures != settings.headGestures || headGestureMedia != settings.headGestureMedia ||
            headGestureMediaScreenOffPause != settings.headGestureMediaScreenOffPause ||
            headGestureNod != settings.headGestureNod || headGestureShake != settings.headGestureShake) {
            headGestures = settings.headGestures
            headGestureMedia = settings.headGestureMedia
            headGestureMediaScreenOffPause = settings.headGestureMediaScreenOffPause
            headGestureNod = settings.headGestureNod
            headGestureShake = settings.headGestureShake
            updateHeadGestures()
        }
        if (remindersChanged && batteryStateValid && ::currentBatteryParams.isInitialized)
            MiuiStrongToastUtil.showPodsNotificationByMiuiBt(mContext, currentBatteryParams, mDevice, lowBatterySettings,
                modelNumber = currentPodsInfo?.modelNumber)
    }

    private fun updateConversationPhoneVolume(enabled: Boolean) {
        conversationPhoneVolume = enabled
        if (!enabled && !conversationPauseMedia) resetConversationVolume()
    }

    private fun updateConversationPauseMedia(enabled: Boolean) {
        if (!enabled) conversationMedia?.finish(canResumeConversationMedia())
        resetConversationVolume()
        conversationPauseMedia = enabled
        if (enabled && conversationAwarenessActive &&
            confirmedSettings()[HyperPodsPrefsKey.CONVERSATION_AWARENESS] == 1)
            handleConversationMedia(1, wasActive = false)
    }

    @Synchronized
    private fun updateEarDetectionSettings(enabled: Boolean, switchToSpeaker: Boolean) {
        earDetection = enabled
        autoSwitchToSpeaker = switchToSpeaker
        routeRetryCount = 0
        updateAudioForEarState()
    }

    private val routeCallback = object : MediaRouter2.RouteCallback() {
        override fun onRoutesUpdated(routes: List<MediaRoute2Info>) {
            if (BuildConfig.DEBUG) Log.v(TAG, "routes updated (${routes.size})")
            this@L2CAPController.routes = routes
            synchronized(this@L2CAPController) {
                if (mContext != null && wantsHeadphoneRoute()) restoreHeadphoneRoute()
            }
        }
    }
    private val controllerCallback = object : MediaRouter2.ControllerCallback() {
        override fun onControllerUpdated(controller: MediaRouter2.RoutingController) {
            handleAudioRouteChanged()
        }
    }
    private val transferCallback = object : MediaRouter2.TransferCallback() {
        override fun onTransfer(oldController: MediaRouter2.RoutingController, newController: MediaRouter2.RoutingController) {
            handleAudioRouteChanged()
        }
        override fun onTransferFailure(route: MediaRoute2Info) {
            handleAudioRouteFailure(route)
        }
    }
    // Callbacks and delayed route tasks share the same optional-operation boundary.
    private fun runAudioRouteTask(block: () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Media route task failed", error)
            synchronized(this@L2CAPController) {
                runCatching { recordFailure(diagnosticsSnapshot(), "media_route_failed") }
            }
        }
    }

    private fun startRoutesScan() {
        val executor = Executor { p0 ->
            CoroutineScope(Dispatchers.IO).launch { runAudioRouteTask { p0?.run() } }
        }

        val preferredFeature = listOf(MediaRoute2Info.FEATURE_LIVE_AUDIO, MediaRoute2Info.FEATURE_LIVE_VIDEO)
        mediaRouter.registerRouteCallback(executor, routeCallback, RouteDiscoveryPreference.Builder(preferredFeature, true).build())
        mediaRouter.registerControllerCallback(executor, controllerCallback)
        mediaRouter.registerTransferCallback(executor, transferCallback)
        scanToken = mediaRouter.requestScan(MediaRouter2.ScanRequest.Builder().build())
    }

    private fun stopRoutesScan() {
        scanToken?.let { mediaRouter.cancelScanRequest(it) }
        mediaRouter.unregisterRouteCallback(routeCallback)
        mediaRouter.unregisterControllerCallback(controllerCallback)
        mediaRouter.unregisterTransferCallback(transferCallback)
        scanToken = null
    }

    private val packetCallback = object : AACPManager.PacketCallback {
        override fun onBatteryInfoReceived(batteryInfo: ByteArray) {
            if (!AirPodsNotifications.BatteryNotification.setBattery(batteryInfo)) {
                Log.w(TAG, "Ignoring incomplete battery packet (${batteryInfo.size} bytes)")
                return
            }
            handleBatteryChanged(batteryInfo)
        }

        override fun onEarDetectionReceived(earDetection: ByteArray) {
            handleEarDetectionPacket(earDetection)
        }

        override fun onConversationAwarenessReceived(conversationAwareness: ByteArray) {
            AirPodsNotifications.ConversationalAwarenessNotification.setData(conversationAwareness)
            val status = AirPodsNotifications.ConversationalAwarenessNotification.status.toInt()
            val wasActive = conversationAwarenessActive
            if (status in 1..3 || status in 6..9) {
                conversationAwarenessActive = status in 1..3
                if (conversationAwarenessActive) cancelSinglePodAncRestore()
            }
            if (conversationRecoveryWear != null && (status in 1..3 || status in 6..9))
                conversationEndDuringRecovery = status in 6..9
            if (confirmedSettings()[HyperPodsPrefsKey.CONVERSATION_AWARENESS] != 1) return
            if (status !in 1..3 && status !in 6..9) return
            if (conversationPauseMedia) {
                handleConversationMedia(status, wasActive)
                return
            }
            if (!conversationPhoneVolume) return
            if (conversationRouteId != null && !conversationRouteIsSelected()) resetConversationVolume()
            if (status in 1..3) {
                // AACP reports can arrive while music is routed to the phone or
                // another headset. Bind both ducking and restoration to our route.
                conversationRouteId = selectedHeadphoneRouteId() ?: return
                conversationRestoreJob?.cancel()
                conversationRestoreJob = null
            } else if (conversationRouteId == null) return
            runCatching { conversationVolume.onStatus(status, smoothRestore = true) }
                .onFailure { Log.w(TAG, "Unable to adjust conversation volume") }
            if (status in 1..3) {
                scheduleConversationTimeout()
            } else {
                conversationTimeout?.cancel()
                smoothlyRestoreConversationVolume()
            }
        }

        override fun onControlCommandReceived(controlCommand: ByteArray) {
            val command = AACPManager.ControlCommand.fromByteArray(controlCommand)
            val key = PodsSettings.keyFor(command.identifier)
            val value = command.value.firstOrNull()?.toInt()?.and(0xff)
            if (key != null && value != null) {
                if (key == lastSettingKey && lastSettingStatus == "sent" && !pendingSettings.containsKey(key)) {
                    lastSettingStatus = "reported"
                    recordEvent("setting", "reported", key)
                }
                pendingSettings[key]?.takeIf { it.value == value }?.let {
                    pendingSettings.remove(key)
                    failedSettings.remove(key)
                    it.timeout.cancel()
                    sendSettingResult(key, true)
                }
                if (key !in pendingSettings && failedSettings[key] == value && PodsSettings.knownValue(key, value)) {
                    failedSettings.remove(key)
                    sendSettingResult(key, true, status = "reported")
                }
                if (key == HyperPodsPrefsKey.CONVERSATION_AWARENESS && value != 1) {
                    conversationAwarenessActive = false
                    resetConversationVolume()
                }
                if (key == HyperPodsPrefsKey.SINGLE_POD_ANC && value != 1) cancelSinglePodAncRestore()
                sendSettingsState()
            }
            if (command.identifier == AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE.value) {
                AirPodsNotifications.ANC.setStatus(byteArrayOf(command.value.takeIf { it.isNotEmpty() }?.get(0) ?: 0x00.toByte()))
                currentAnc = AirPodsNotifications.ANC.status
                changeUIAncStatus(currentAnc)
                if (singlePodAnc.onMode(currentAnc, singlePodAncEnabled(), SystemClock.elapsedRealtime()))
                    restoreSinglePodAnc()
            }
        }

        override fun onCustomEqReceived(customEq: CustomEq) {
            if (lastSettingKey == PodsSettings.CUSTOM_EQ)
                sendSettingResult(PodsSettings.CUSTOM_EQ, true, status = "reported")
            else sendSettingsState()
        }

        override fun onDeviceInformationReceived(deviceInformation: AACPManager.Companion.AirPodsInformation) {
            val previousModelNumber = currentPodsInfo?.modelNumber
            currentPodsInfo = deviceInformation
            val model = AirPodsModels.getModelByModelNumber(deviceInformation.modelNumber)
            if (Capability.STEM_CONFIG in model?.capabilities.orEmpty()) aacpManager?.restoreNativeStemControls()
            updateHeadGestures()
            if (pendingRename == deviceInformation.name) {
                pendingRename = null
                renameTimeout?.cancel()
                renameTimeout = null
                runCatching {
                    if (mDevice.setAlias(deviceInformation.name) != BluetoothStatusCodes.SUCCESS) Log.w(TAG, "Bluetooth alias update was rejected")
                }
                    .onFailure { Log.w(TAG, "Unable to update Bluetooth alias") }
                sendSettingResult(PodsSettings.RENAME, true)
                MiuiStrongToastUtil.showPodsNotificationByMiuiBt(mContext, currentBatteryParams, mDevice, lowBatterySettings,
                    modelNumber = currentPodsInfo?.modelNumber)
            } else if (previousModelNumber != deviceInformation.modelNumber &&
                PodsIslandData.modelForIcons(deviceInformation.modelNumber) != null && ::currentBatteryParams.isInitialized) {
                // Information can arrive after battery data. Replace the temporary icon now,
                // without treating cached battery values as a new low-battery reading.
                MiuiStrongToastUtil.showPodsNotificationByMiuiBt(mContext, currentBatteryParams, mDevice, lowBatterySettings,
                    modelNumber = deviceInformation.modelNumber)
            }
            sendConnectedStatus()
        }

        override fun onHeadTrackingReceived(headTracking: ByteArray) {
            val manager = aacpManager ?: return
            val at = SystemClock.elapsedRealtime()
            val motion = HeadTrackingCodec.parseMotion(headTracking)
            if (motion != null) lastHeadTrackingSampleAt = at
            val discovered = manager.headTrackingServiceId
            if (headTrackingStream.active && discovered != null && discovered != lastHeadTrackingService) {
                switchHeadTrackingService(manager, lastHeadTrackingService, discovered)
            }
            headGestureCalls?.onMotion(motion, at)
            headPreview.onMotion(motion, at)
        }

        override fun onUnknownPacketReceived(packet: ByteArray) {

        }

        override fun onProximityKeysReceived(proximityKeys: ByteArray) {
//            TODO("Not yet implemented")
        }

        override fun onStemPressReceived(stemPress: ByteArray) {
            if (runCatching { aacpManager?.parseStemPressResponse(stemPress)?.first }.getOrNull() ==
                AACPManager.Companion.StemPressType.LONG_PRESS) cancelSinglePodAncRestore()
        }

        override fun onAudioSourceReceived(audioSource: ByteArray) {
//            TODO("Not yet implemented")
        }

        override fun onOwnershipChangeReceived(owns: Boolean) {
//            TODO("Not yet implemented")
        }

        override fun onConnectedDevicesReceived(connectedDevices: List<AACPManager.Companion.ConnectedDevice>) {
//            TODO("Not yet implemented")
        }

        override fun onOwnershipToFalseRequest(
            sender: String,
            reasonReverseTapped: Boolean
        ) {
//            TODO("Not yet implemented")
        }

        override fun onShowNearbyUI(sender: String) {

        }
    }

    @Synchronized
    fun connectPod(context: Context, device: BluetoothDevice) {
        if (connectionJob?.isActive == true && mContext != null && mDevice == device) return
        if (mContext != null && mDevice != device) disconnectedPod(context, mDevice)
        val newDeviceSession = mContext == null
        if (newDeviceSession) finishControlRecovery()
        if (newDeviceSession) ++audioSessionId
        val thisSession = ++sessionId
        mContext = context
        mDevice = device
        audioConnectionState = BluetoothProfile.STATE_CONNECTED
        resetControlState()
        connectionState = "connecting"
        initialStatusRetries = 0
        lastStatusFailure = ""
        lastRecordedFailure = ""
        lastSettingKey = ""
        lastSettingStatus = ""
        if (newDeviceSession) lastTimelineState = ""
        if (newDeviceSession) context.registerReceiver(broadcastReceiver, IntentFilter().apply {
            this.addAction(HyperPodsAction.ACTION_APP_SETTINGS_CHANGED)
            this.addAction(HyperPodsAction.ACTION_ANC_SELECT)
            this.addAction(HyperPodsAction.ACTION_PODS_UI_INIT)
            this.addAction(HyperPodsAction.ACTION_EAR_DETECTION_SWITCH_CHANGED)
            this.addAction(HyperPodsAction.ACTION_GET_PODS_MAC)
            this.addAction(HyperPodsAction.ACTION_PODS_SETTINGS_CHANGED)
            this.addAction(HyperPodsAction.ACTION_PODS_RENAME)
            this.addAction(HyperPodsAction.ACTION_PODS_STATUS_RETRY)
            this.addAction(HyperPodsAction.ACTION_PODS_DIAGNOSTICS_REQUEST)
            this.addAction(HyperPodsAction.ACTION_HEAD_TRACKING_COMMAND)
            this.addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
        }, Context.RECEIVER_EXPORTED)
        sendDiagnostics()

        MediaControl.mContext = mContext
        if (newDeviceSession) {
            mediaRouter = MediaRouter2.getInstance(context)
            startRoutesScan()
        }

        val uuid = ParcelUuid.fromString("74ec2172-0bad-4d01-8f77-997b2be0722a")

        fun getBtSocket(): BluetoothSocket {
            // Android 17 removed the six-argument convenience constructor on this
            // build and added BluetoothAdapter before BluetoothDevice. Find its
            // extended equivalent while keeping TYPE_L2CAP (3):
            // BluetoothDevice.createL2capChannel() now creates TYPE_LE (4).
            val prefix = arrayOf(
                BluetoothAdapter::class.java,
                BluetoothDevice::class.java,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                ParcelUuid::class.java,
            )
            val constructor = BluetoothSocket::class.java.declaredConstructors
                .filter { it.parameterTypes.size >= prefix.size }
                .filter { candidate ->
                    prefix.indices.all { candidate.parameterTypes[it] == prefix[it] }
                }
                .minByOrNull { it.parameterCount }
                ?: throw NoSuchMethodException(
                    "No compatible classic L2CAP BluetoothSocket constructor: " +
                        BluetoothSocket::class.java.declaredConstructors.joinToString { it.toString() }
                )

            val args = constructor.parameterTypes.mapIndexed { index, type ->
                when (index) {
                    0 -> BluetoothAdapter.getDefaultAdapter()
                    1 -> device
                    2 -> 3 // BluetoothSocket.TYPE_L2CAP (classic BR/EDR)
                    3, 4 -> true // authenticated and encrypted
                    5 -> 0x1001 // AirPods AAP PSM
                    6 -> uuid
                    else -> when (type) {
                        Boolean::class.javaPrimitiveType -> false
                        Int::class.javaPrimitiveType -> 0
                        Long::class.javaPrimitiveType -> 0L
                        String::class.java -> "HyperPods"
                        android.content.AttributionSource::class.java -> context.attributionSource
                        else -> null
                    }
                }
            }.toTypedArray()
            constructor.isAccessible = true
            Log.i(TAG, "using BluetoothSocket constructor: $constructor")
            return constructor.newInstance(*args) as BluetoothSocket
        }

        val requestRevision = appSettingsRevision
        connectionJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                // Binder may ignore cancellation. A single detached read delivers late policy
                // only if this session and revision still match; it cannot stall socket setup.
                val settingsRequest = CompletableDeferred<Unit>()
                AppPreferences.requestRemote(context) { policy ->
                    synchronized(this@L2CAPController) { applyInitialPolicy(thisSession, requestRevision, policy) }
                    settingsRequest.complete(Unit)
                }
                delay(500)
                withTimeoutOrNull(1000) { settingsRequest.await() }
                synchronized(this@L2CAPController) {
                    ensureActive()
                    if (sessionId != thisSession) throw CancellationException("Obsolete AirPods session")
                }
                recoverControlSession(context, device, thisSession, ::getBtSocket)
            } finally {
                synchronized(this@L2CAPController) {
                    if (sessionId == thisSession) {
                        connectionJob = null
                        // Keep the receiver available for manual recovery after
                        // the bounded automatic attempts have been exhausted.
                        sendDiagnostics(force = true)
                    }
                }
            }
        }
    }

    private fun failControlChannel(expectedSocket: BluetoothSocket, generation: Long, reason: String,
        stillFailed: () -> Boolean = { true }): Boolean {
        synchronized(this@L2CAPController) {
            if (sessionId != generation || socket !== expectedSocket ||
                localControlClose?.first === expectedSocket || !stillFailed()) return false
            recoveryProbePending = false
            beginControlRecovery()
            connectionState = "failed"
            lastStatusFailure = reason
            localControlClose = expectedSocket to reason
            sendDiagnostics()
        }
        runCatching { expectedSocket.close() }
        return true
    }

    @Synchronized
    internal fun beginControlRecovery() {
        if (recoveryState.isNotEmpty()) return
        recoveryState = "recovering"
        recoveryTimeout?.cancel()
        val audioGeneration = audioSessionId
        recoveryTimeout = CoroutineScope(Dispatchers.Default).launch {
            delay(10000)
            synchronized(this@L2CAPController) {
                ensureActive()
                if (audioSessionId != audioGeneration) return@launch
                finishControlRecovery("failed")
                resetConversationVolume()
            }
        }
        sendDiagnostics()
    }

    private fun finishControlRecovery(state: String = "") {
        recoveryTimeout?.cancel()
        recoveryTimeout = null
        recoveryState = state
        recoveryProbePending = false
        sendDiagnostics()
    }

    private fun retainConversationForControlRecovery() {
        if (conversationMedia == null || audioConnectionState != BluetoothProfile.STATE_CONNECTED ||
            !conversationRouteIsSelected() || phoneInCall() || audioManager?.mode != AudioManager.MODE_NORMAL) {
            resetConversationVolume()
            return
        }
        if (conversationRecoveryWear == null && earDetectionStateValid) {
            conversationRecoveryWear = currentEarDetectionParams
            conversationEndDuringRecovery = !conversationAwarenessActive
        }
        conversationRestoreJob?.cancel()
        conversationRestoreJob = null
    }

    private fun finishConversationRecovery() {
        if (conversationRecoveryWear == null || !initialStatusReady() ||
            confirmedSettings()[HyperPodsPrefsKey.CONVERSATION_AWARENESS] != 1) return
        val previous = conversationRecoveryWear!!
        val wearEnded = if (isSingleBody()) {
            (previous.left == EarDetectionStatus.IN_EAR || previous.right == EarDetectionStatus.IN_EAR) &&
                currentEarDetectionParams.left != EarDetectionStatus.IN_EAR &&
                currentEarDetectionParams.right != EarDetectionStatus.IN_EAR
        } else {
            previous.left == EarDetectionStatus.IN_EAR && currentEarDetectionParams.left != EarDetectionStatus.IN_EAR ||
                previous.right == EarDetectionStatus.IN_EAR && currentEarDetectionParams.right != EarDetectionStatus.IN_EAR
        }
        if (wearEnded || !canResumeConversationMedia()) {
            resetConversationVolume()
            return
        }
        conversationRecoveryWear = null
        if (conversationEndDuringRecovery) finishConversationMedia()
        conversationEndDuringRecovery = false
    }

    // This frame preceded stalled control channels in captured sessions. The final
    // two bytes were filtered, so probe for a reply before replacing the socket.
    internal fun shouldProbeAfterFrame(packet: ByteArray) = packet.size == 6 &&
        packet[0] == 2.toByte() && packet[1] == 0.toByte() &&
        packet[2] == 4.toByte() && packet[3] == 0.toByte()

    internal suspend fun CoroutineScope.probeAfterFrame(manager: AACPManager, generation: Long,
        audioGeneration: Long) {
        fun isCurrent() = sessionId == generation && audioSessionId == audioGeneration &&
            aacpManager === manager && socket === manager.socket && connectionState == "connected" &&
            audioConnectionState == BluetoothProfile.STATE_CONNECTED && manualStatusProbe?.isActive != true

        delay(1000)
        val packetsAtRequest = synchronized(this@L2CAPController) {
            ensureActive()
            if (!isCurrent() || silentFrameProbeAudioSession == audioGeneration) return
            beginControlRecovery()
            recoveryProbePending = true
            val before = manager.receivedPacketCount
            if (!manager.sendNotificationRequest()) {
                finishControlRecovery("failed")
                return
            }
            silentFrameProbeAudioSession = audioGeneration
            initialStatusRetries++
            recordEvent("sync", "frame_probe")
            sendDiagnostics()
            before
        }
        delay(3000)
        synchronized(this@L2CAPController) {
            ensureActive()
            if (!isCurrent()) return
            recoveryProbePending = false
            if (manager.receivedPacketCount != packetsAtRequest) {
                if (initialStatusReady()) finishControlRecovery()
                return
            }
        }
        failControlChannel(manager.socket, generation, "frame_probe_no_reply") {
            ensureActive()
            isCurrent() && manager.receivedPacketCount == packetsAtRequest
        }
    }

    private fun hasIncompleteInCaseStatus(): Boolean {
        if (!earDetectionStateValid || !::currentEarDetectionParams.isInitialized ||
            !isInCaseStatus(currentEarDetectionParams.left) || !isInCaseStatus(currentEarDetectionParams.right)) return false
        val (left, right, case) = AirPodsNotifications.BatteryNotification.getBattery()
        return case.isAvailable && (!left.isAvailable || !right.isAvailable)
    }

    internal suspend fun CoroutineScope.probeStaleCaseStatus(
        manager: AACPManager, generation: Long, audioGeneration: Long, quietMs: Long = CASE_STATUS_QUIET_MS,
    ) {
        fun isCurrent() = sessionId == generation && audioSessionId == audioGeneration &&
            aacpManager === manager && socket === manager.socket && connectionState == "connected" &&
            audioConnectionState == BluetoothProfile.STATE_CONNECTED

        fun canProbe() = isCurrent() && caseProbeAudioSession != audioGeneration &&
            manualStatusProbe?.isActive != true && hasIncompleteInCaseStatus()

        delay(quietMs)
        var packetCount: Int? = null
        // A new report restarts the quiet interval. The eventual request remains
        // a single attempt, even if the control socket is later replaced.
        while (packetCount == null) {
            val remaining = synchronized(this@L2CAPController) {
                ensureActive()
                if (!canProbe()) return
                val quietFor = (SystemClock.elapsedRealtime() - manager.lastStatusAtElapsed).coerceAtLeast(0)
                val waitMs = (quietMs - quietFor).coerceAtLeast(0)
                if (waitMs == 0L) {
                    caseProbeAudioSession = audioGeneration
                    val beforeRequest = manager.receivedPacketCount
                    if (!manager.sendNotificationRequest()) return
                    packetCount = beforeRequest
                    initialStatusRetries++
                    recordEvent("sync", "case_probe")
                    sendDiagnostics()
                }
                waitMs
            }
            if (remaining > 0) delay(remaining)
        }
        delay(3000)
        failControlChannel(manager.socket, generation, "case_probe_no_reply") {
            ensureActive()
            isCurrent() && manualStatusProbe?.isActive != true && hasIncompleteInCaseStatus() &&
                manager.receivedPacketCount == packetCount
        }
    }

    private fun coreStatusReady(): Boolean = earDetectionStateValid &&
        ::currentEarDetectionParams.isInitialized && initialBatteryAndInfoReady()

    private fun initialBatteryAndInfoReady(): Boolean {
        if (!batteryStateValid || currentPodsInfo == null) return false
        if (!earDetectionStateValid || !::currentEarDetectionParams.isInitialized) return true
        val wear = listOf(currentEarDetectionParams.left, currentEarDetectionParams.right)
        // An out-of-case ear must have its own reading. A disconnected in-case peer
        // and the case itself are not required for a valid single-ear session.
        return AirPodsNotifications.BatteryNotification.getBattery().take(2).zip(wear).all { (battery, status) ->
            isInCaseStatus(status) || (battery.isAvailable && battery.status != BatteryStatus.NEED_AGAIN)
        }
    }

    private fun requestHeadsetStatus(manager: AACPManager, fullRecovery: Boolean = false): Boolean =
        // STATUS still sends feature flags once if unsolicited core reports arrived first.
        manager.requestInitialStatus(full = fullRecovery && !coreStatusReady())

    private fun finishInitialStatus(manager: AACPManager, generation: Long, expectedPacketCount: Int?) {
        val reconnect = synchronized(this@L2CAPController) {
            if (sessionId != generation || aacpManager !== manager || initialStatusReady() ||
                (expectedPacketCount != null && manager.receivedPacketCount != expectedPacketCount)) false else {
                lastStatusFailure = "status_timeout"
                sendDiagnostics()
                // Keep a working session when only some setting reports are missing.
                !coreStatusReady()
            }
        }
        if (reconnect) failControlChannel(manager.socket, generation, "status_timeout") {
            aacpManager === manager && !coreStatusReady() &&
                (expectedPacketCount == null || manager.receivedPacketCount == expectedPacketCount)
        }
    }

    internal suspend fun CoroutineScope.recoverControlSession(context: Context, device: BluetoothDevice,
        thisSession: Long, getBtSocket: () -> BluetoothSocket) {
        // AACP can fail while A2DP remains connected. Retry only this socket,
        // retaining the UI receiver and physical audio route.
        for (attempt in 0..MAX_CONTROL_RETRIES) {
            if (attempt > 0) {
                delay(1000L shl (attempt - 1))
                synchronized(this@L2CAPController) {
                    ensureActive()
                    if (sessionId != thisSession) throw CancellationException("Obsolete AirPods session")
                    resetControlState()
                    connectionState = "connecting"
                    recordEvent("retry", attempt.toString())
                    sendConnectedStatus()
                    changeUIBatteryStatus(currentBatteryParams)
                    MiuiStrongToastUtil.showPodsNotificationByMiuiBt(context, currentBatteryParams, device, lowBatterySettings,
                        modelNumber = currentPodsInfo?.modelNumber)
                }
            }
            runControlAttempt(context, device, thisSession, allowEarlyReconnect = attempt < MAX_CONTROL_RETRIES,
                getBtSocket = getBtSocket)
        }
    }

    internal suspend fun CoroutineScope.runControlAttempt(context: Context, device: BluetoothDevice,
        thisSession: Long, allowEarlyReconnect: Boolean = true, getBtSocket: () -> BluetoothSocket) {
        val connectingSocket = try {
            getBtSocket()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "failed to create AirPods socket", e)
            synchronized(this@L2CAPController) {
                if (sessionId == thisSession) {
                    connectionState = "failed"
                    lastStatusFailure = "socket_create_failed"
                    sendDiagnostics()
                }
            }
            return
        }
        val connectFinished = AtomicBoolean(false)
        var connectWatchdog: Job? = null
        try {
            synchronized(this@L2CAPController) {
                ensureActive()
                if (sessionId != thisSession) throw CancellationException("Obsolete AirPods session")
                socket = connectingSocket
            }
            connectWatchdog = launch(Dispatchers.Default) {
                delay(CONTROL_CONNECT_TIMEOUT_MS)
                val shouldClose = synchronized(this@L2CAPController) {
                    sessionId == thisSession && socket === connectingSocket &&
                        connectFinished.compareAndSet(false, true)
                }
                if (shouldClose) runCatching { connectingSocket.close() }
            }
            Log.d(TAG, "connecting AirPods!")
            connectingSocket.connect()
            if (!connectFinished.compareAndSet(false, true)) throw java.io.IOException("Control connection timed out")
            ensureActive()
        } catch (e: CancellationException) {
            runCatching { connectingSocket.close() }
            synchronized(this@L2CAPController) {
                if (socket === connectingSocket) socket = null
            }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "failed to connect to AirPods control socket", e)
            runCatching { connectingSocket.close() }
            synchronized(this@L2CAPController) {
                if (sessionId == thisSession) {
                    if (socket === connectingSocket) socket = null
                    connectionState = "failed"
                    lastStatusFailure = "socket_connect_failed"
                    sendDiagnostics()
                }
            }
            return
        } finally {
            connectFinished.set(true)
            connectWatchdog?.cancel()
        }

        Log.d(TAG, "connected!")
        val connectedSocket = connectingSocket
        val writeFailure = AtomicReference<AACPWriter.Failure?>()
        val writer = AACPWriter(connectedSocket) { writeFailure.set(it) }
        val manager = AACPManager(connectedSocket, writer::send)
        var statusRequestJob: Job? = null
        var frameProbeJob: Job? = null
        var staleCaseProbeJob: Job? = null
        var sessionFailure = "packet_processing_failed"
        try {
            val audioGeneration = synchronized(this@L2CAPController) {
                ensureActive()
                if (sessionId != thisSession) throw CancellationException("Obsolete AirPods session")
                aacpManager = manager
                customEqConnectionId++
                connectionState = "connected"
                lastStatusFailure = ""
                manager.setPacketCallback(packetCallback)
                updateHeadGestures()
                MiuiStrongToastUtil.showPodsNotificationByMiuiBt(context, currentBatteryParams, device, lowBatterySettings,
                    modelNumber = currentPodsInfo?.modelNumber)
                sendConnectedStatus()
                audioSessionId
            }
            sessionFailure = "write_failed"
            if (!manager.requestInitialStatus()) throw java.io.IOException("Initial handshake write failed")
            staleCaseProbeJob = launch(Dispatchers.Default) {
                probeStaleCaseStatus(manager, thisSession, audioGeneration)
            }
            statusRequestJob = launch(Dispatchers.Default) {
                // Retry the missing protocol step on this socket. The reader is already active.
                var missingRequiredReportsAtFullRetry = false
                var packetsAtFullRetry = 0
                var packetsAtLastRetry = 0
                for ((index, waitMs) in listOf(1000L, 2000L, 4000L, 3000L, 5000L, 15000L).withIndex()) {
                    delay(waitMs)
                    if (index == 3) {
                        // After the first full retry, give required reports 3s to arrive.
                        // Device information is sent on connection and can be missed here.
                        ensureActive()
                        if (missingRequiredReportsAtFullRetry && failControlChannel(connectedSocket, thisSession, "status_timeout") {
                                aacpManager === manager && connectionState == "connected" &&
                                    audioConnectionState == BluetoothProfile.STATE_CONNECTED && !initialBatteryAndInfoReady() &&
                                    manager.batteryReceivedAt == 0L && manager.wearReceivedAt == 0L &&
                                    manager.informationReceivedAt == 0L && manager.settingsReceivedAt == 0L &&
                                    manager.receivedPacketCount == packetsAtFullRetry
                            }) return@launch
                        continue
                    }
                    val stop = synchronized(this@L2CAPController) {
                        ensureActive()
                        if (sessionId != thisSession || aacpManager !== manager || connectionState != "connected" ||
                            statusSyncComplete() || !connectedSocket.isConnected) true
                        else {
                            // Keep the full wait window on the last socket for slower firmware.
                            if (index == 2 && allowEarlyReconnect) {
                                missingRequiredReportsAtFullRetry = !initialBatteryAndInfoReady()
                                packetsAtFullRetry = manager.receivedPacketCount
                            }
                            if (index == 5) packetsAtLastRetry = manager.receivedPacketCount
                            initialStatusRetries++
                            recordEvent("sync", "request")
                            Log.i(TAG, "Initial headset status incomplete; retrying ${manager.initializationStage}")
                            lastStatusFailure = if (requestHeadsetStatus(manager, fullRecovery = index >= 2)) "" else "write_failed"
                            sendDiagnostics()
                            false
                        }
                    }
                    if (stop) return@launch
                }
                delay(3000)
                ensureActive()
                finishInitialStatus(manager, thisSession, packetsAtLastRetry)
            }
            // Read handshake and feature acknowledgements immediately, without fixed sleeps.
            while (connectedSocket.isConnected) {
                val buffer = ByteArray(1024)
                sessionFailure = "read_failed"
                val bytesRead = connectedSocket.inputStream.read(buffer)
                ensureActive()
                if (bytesRead == -1) {
                    sessionFailure = "stream_closed"
                    throw java.io.IOException("AirPods control stream closed")
                }
                if (bytesRead > 0) synchronized(this@L2CAPController) {
                    ensureActive()
                    if (sessionId != thisSession) throw CancellationException("Obsolete AirPods session")
                    sessionFailure = "packet_processing_failed"
                    val packet = buffer.copyOfRange(0, bytesRead)
                    val packetsBeforeRead = manager.receivedPacketCount
                    manager.receivePacket(packet)
                    if (allowEarlyReconnect && silentFrameProbeAudioSession != audioGeneration &&
                        frameProbeJob?.isActive != true && shouldProbeAfterFrame(packet)) {
                        frameProbeJob = launch(Dispatchers.Default) {
                            probeAfterFrame(manager, thisSession, audioGeneration)
                        }
                    }
                    if (initialStatusReady()) {
                        lastStatusFailure = ""
                        if (!recoveryProbePending && recoveryState.isNotEmpty() &&
                            manager.receivedPacketCount > packetsBeforeRead) finishControlRecovery()
                        finishConversationRecovery()
                    }
                    // Pose streams are high frequency. Report state transitions and
                    // explicit diagnostic refreshes, not one IPC broadcast per sample.
                    if (bytesRead < 6 || buffer[4] != AACPManager.Companion.Opcodes.HEADTRACKING) sendDiagnostics()
                }
            }
            sessionFailure = "socket_disconnected"
            throw java.io.IOException("AirPods control socket disconnected")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AirPods status session ended", e)
            synchronized(this@L2CAPController) {
                if (sessionId == thisSession) {
                    beginControlRecovery()
                    recoveryProbePending = false
                    connectionState = "failed"
                    lastStatusFailure = writeFailure.get()?.code
                        ?: localControlClose?.takeIf { it.first === connectedSocket }?.second
                        ?: sessionFailure
                    sendDiagnostics()
                }
            }
        } finally {
            statusRequestJob?.cancel()
            frameProbeJob?.cancel()
            staleCaseProbeJob?.cancel()
            writer.close()
            synchronized(this@L2CAPController) {
                if (aacpManager === manager) {
                    clearHeadTracking()
                    retainConversationForControlRecovery()
                    aacpManager = null
                }
                if (socket === connectedSocket) socket = null
                if (localControlClose?.first === connectedSocket) localControlClose = null
                if (sessionId == thisSession) {
                    clearPendingSettings()
                    sendSettingsState()
                }
            }
        }
    }

    private fun clearPendingSettings() {
        val interrupted = pendingSettings.keys.toList() + listOfNotNull(
            PodsSettings.RENAME.takeIf { pendingRename != null })
        pendingSettings.values.forEach { it.timeout.cancel() }
        pendingSettings.clear()
        failedSettings.clear()
        pendingOffSelection = false
        pendingRename = null
        renameTimeout?.cancel()
        renameTimeout = null
        interrupted.forEach { sendSettingResult(it, false, status = "interrupted") }
    }

    private fun resetControlState() {
        manualStatusProbe?.cancel()
        manualStatusProbe = null
        localControlClose = null
        singlePodAnc.reset()
        singlePodAncRestoreAttempts = 0
        retainConversationForControlRecovery()
        conversationAwarenessActive = false
        clearHeadTracking()
        clearPendingSettings()
        batteryStateValid = false
        earDetectionStateValid = false
        mShowedConnectedToast = false
        lastCaseConnected = false
        currentPodsInfo = null
        currentAnc = 0
        aacpManager = null
        lastSettingsState = null
        lastDiagnostics = null
        AirPodsNotifications.BatteryNotification.reset()
        AirPodsNotifications.EarDetection.reset()
        lastPrimaryComponent = null
        lastTimelineStage = ""
        currentBatteryParams = BatteryParams(PodBatteryParams(), PodBatteryParams(), PodBatteryParams())
    }

    @Synchronized
    fun onAudioConnectionState(context: Context, device: BluetoothDevice, previous: Int, state: Int, recognized: Boolean) {
        val current = mContext != null && ::mDevice.isInitialized && mDevice == device
        if ((!recognized && !current) || previous !in 0..3 || state !in 0..3 || previous == state) return
        // A2DP events can precede control setup or arrive after its receiver was removed.
        if (current) {
            audioConnectionState = state
            if (state != BluetoothProfile.STATE_CONNECTED) resetConversationVolume()
        }
        runCatching {
            recordEvent("audio", "$previous,$state", context = context)
            if (current) sendDiagnostics(force = true)
        }.onFailure { Log.w(TAG, "Unable to report A2DP state") }
    }

    @Synchronized
    fun disconnectedPod(context: Context, device: BluetoothDevice) {
        if (::mDevice.isInitialized && device != mDevice) return
        singlePodAnc.reset()
        singlePodAncRestoreAttempts = 0
        conversationAwarenessActive = false
        clearHeadTracking()
        ++sessionId
        ++audioSessionId
        finishControlRecovery()
        manualStatusProbe?.cancel()
        manualStatusProbe = null
        clearPendingSettings()
        resetConversationVolume()
        headphoneRouteId = null
        speakerSwitchJob?.cancel()
        speakerSwitchJob = null
        switchedToSpeaker = false
        pendingAudioRoute = null
        routeRetryJob?.cancel()
        routeRetryJob = null
        routeTransferTimeout?.cancel()
        routeTransferTimeout = null
        routeRetryCount = 0
        connectionJob?.cancel()
        connectionJob = null
        socket?.let { runCatching { it.close() } }
        socket = null

        mContext?.let {
            runCatching { stopRoutesScan() }
            cancelPodsNotificationByMiuiBt(it, device)
            Intent(HyperPodsAction.ACTION_PODS_DISCONNECTED).apply {
                putExtra("initialization_failed", lastStatusFailure.isNotEmpty())
                HyperPodsBroadcasts.send(it, this)
            }
            runCatching { it.unregisterReceiver(broadcastReceiver) }
        }

        mShowedConnectedToast = false
        lastCaseConnected = false
        batteryStateValid = false
        earDetectionStateValid = false
        AirPodsNotifications.BatteryNotification.reset()
        AirPodsNotifications.EarDetection.reset()
        pausedAudio = false
        currentAnc = 0
        currentPodsInfo = null
        routes = emptyList()
        aacpManager = null
        connectionState = "disconnected"
        sendDiagnostics(force = true)
        mContext = null
        MediaControl.mContext = null
        lastSettingsState = null
        lastDiagnostics = null
    }

    fun sendPacket(packet: String) {
        val fromHex = packet.split(" ").map { it.toInt(16).toByte() }
        sendPacket(fromHex.toByteArray())
    }

    @Synchronized
    fun sendPacket(packet: ByteArray) {
        aacpManager?.sendPacket(packet)
    }

    @Synchronized
    fun setANCMode(mode: Int) {
        if (recoveryState.isNotEmpty()) {
            sendSettingResult(PodsSettings.NOISE_MODE, false, status = "interrupted")
            return
        }
        Log.d(TAG, "setANCMode: $mode")
        if (pendingOffSelection) return
        // A user choice must replace the automatic request, not be rejected by
        // its pending confirmation. Do not cancel an unrelated user request.
        cancelSinglePodAncRestore()
        singlePodAnc.selectMode(mode)
        val model = currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)
        val offOptionConfirmed = confirmedSettings()[HyperPodsPrefsKey.ALLOW_OFF_OPTION] == 1 &&
            aacpManager?.isAwaitingReport(AACPManager.Companion.ControlCommandIdentifiers.ALLOW_OFF_OPTION) == false
        if (mode == 1 && PodsSettings.supports(HyperPodsPrefsKey.ALLOW_OFF_OPTION, model) &&
            !offOptionConfirmed) {
            if (pendingSettings.containsKey(PodsSettings.NOISE_MODE)) return
            // Some firmware never echoes this option. Continue after writing it,
            // retain its unconfirmed flag, and confirm success from listening mode instead.
            pendingOffSelection = true
            sendSetting(HyperPodsPrefsKey.ALLOW_OFF_OPTION, 1)
            return
        }
        sendSetting(PodsSettings.NOISE_MODE, mode)
    }

    private fun initialStatusReady(): Boolean {
        val model = currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber)
        return coreStatusReady() &&
                (!PodsSettings.supports(PodsSettings.NOISE_MODE, model) || PodsSettings.NOISE_MODE in confirmedSettings())
    }

    // Unread ancillary settings still get bounded refreshes, but must not mark
    // working battery/listening controls as unusable or force a reconnection.
    private fun statusSyncComplete(): Boolean = initialStatusReady() &&
        aacpManager?.featureFlagsSent == true && missingSettings().isEmpty()

    private fun missingSettings(): Set<String> {
        val model = currentPodsInfo?.modelNumber?.let(AirPodsModels::getModelByModelNumber) ?: return emptySet()
        val reported = confirmedSettings()
        return PodsSettings.identifiers.keys.filterTo(mutableSetOf()) {
            it !in PodsSettings.optionalReports && PodsSettings.supports(it, model) && it !in reported
        }
    }

    private fun scheduleSpeakerRoute() {
        if (switchedToSpeaker || speakerSwitchJob?.isActive == true) return
        val generation = audioSessionId
        speakerSwitchJob = CoroutineScope(Dispatchers.Default).launch {
            // Keep the existing pause delay, but never let it outlive a wear
            // change, a disabled setting, or the current Bluetooth session.
            delay(500)
            runAudioRouteTask {
                synchronized(this@L2CAPController) {
                    ensureActive()
                    if (audioSessionId != generation) return@synchronized
                    speakerSwitchJob = null
                    if (mContext == null || !earDetection || !autoSwitchToSpeaker) return@synchronized
                    if (currentEarDetectionParams.left == EarDetectionStatus.IN_EAR ||
                        currentEarDetectionParams.right == EarDetectionStatus.IN_EAR) return@synchronized
                    routes.firstOrNull { it.type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER }?.let {
                        // A wear event must not take over a route selected by the user.
                        if (findHeadphoneRoute(mediaRouter.systemController.selectedRoutes) == null) return@synchronized
                        // Only change the media route. HFP/A2DP must stay connected.
                        switchedToSpeaker = true
                        requestAudioRoute(it)
                    }
                }
            }
        }
    }

    private fun restoreHeadphoneRoute() {
        speakerSwitchJob?.cancel()
        speakerSwitchJob = null
        // Initial wear reports must not reconnect profiles or take over a route
        // selected by the user. Only undo a speaker switch made by this module.
        if (!switchedToSpeaker || mContext == null || pendingAudioRoute != null || routeRetryCount >= 3) return
        val selected = mediaRouter.systemController.selectedRoutes
        if (selected.none { it.type == MediaRoute2Info.TYPE_BUILTIN_SPEAKER } && findHeadphoneRoute(selected) == null) {
            // The user selected another output after our speaker transfer.
            switchedToSpeaker = false
            pausedAudio = false
            routeRetryJob?.cancel()
            routeRetryJob = null
            return
        }
        findHeadphoneRoute(routes)?.let {
            requestAudioRoute(it)
        }
    }

    private fun findHeadphoneRoute(candidates: List<MediaRoute2Info>): MediaRoute2Info? {
        val bluetooth = candidates.filter { it.type == MediaRoute2Info.TYPE_BLUETOOTH_A2DP }.distinctBy { it.id }
        fun address(route: MediaRoute2Info): String? = runCatching {
            MediaRoute2Info::class.java.getMethod("getAddress").invoke(route) as? String
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val byAddress = bluetooth.singleOrNull { address(it)?.equals(mDevice.address, ignoreCase = true) == true }
        val cached = bluetooth.find { it.id == headphoneRouteId &&
            (address(it) == null || address(it)?.equals(mDevice.address, ignoreCase = true) == true) }
        // On ROMs without address metadata, use only an unambiguous name match once,
        // then retain the route ID so renaming cannot break restore/playback.
        val names = listOfNotNull(mDevice.alias, mDevice.name)
        val match = byAddress ?: cached ?: bluetooth.singleOrNull { address(it) == null && it.name.toString() in names }
        if (match != null) headphoneRouteId = match.id
        return match
    }

    private fun selectedHeadphoneRouteId(): String? {
        if (!::mediaRouter.isInitialized || !::mDevice.isInitialized) return null
        return findHeadphoneRoute(mediaRouter.systemController.selectedRoutes)?.id
    }

    private fun conversationRouteIsSelected(): Boolean =
        conversationRouteId != null && selectedHeadphoneRouteId() == conversationRouteId

    private fun canResumeConversationMedia(): Boolean =
        mContext != null && conversationRouteIsSelected() && headTrackingWorn() &&
            (!earDetection || isReadyToPlay()) && !pausedAudio && !phoneInCall() &&
            audioManager?.mode == AudioManager.MODE_NORMAL

    private fun handleConversationMedia(status: Int, wasActive: Boolean) {
        if (conversationRecoveryWear != null) {
            conversationEndDuringRecovery = status !in 1..3
            finishConversationRecovery()
            return
        }
        if (conversationRouteId != null && !conversationRouteIsSelected()) resetConversationVolume()
        if (status in 1..3) {
            if (!wasActive) {
                conversationRestoreJob?.cancel()
                conversationRestoreJob = null
                val context = mContext ?: return
                if (!headTrackingWorn() || phoneInCall() || audioManager?.mode != AudioManager.MODE_NORMAL) {
                    resetConversationVolume()
                    return
                }
                // A new utterance while waiting to resume retains the same paused player.
                if (conversationMedia == null) {
                    resetConversationVolume()
                    conversationRouteId = selectedHeadphoneRouteId() ?: return
                    conversationMedia = ConversationMedia(context).also { it.start() }
                }
            }
            if (conversationMedia != null) scheduleConversationTimeout()
        } else {
            finishConversationMedia()
        }
    }

    private fun finishConversationMedia() {
        conversationTimeout?.cancel()
        val media = conversationMedia
        if (media == null || !canResumeConversationMedia() ||
            (!media.awaitingPause && audioManager?.isMusicActive != true)) {
            media?.finish(canResumeConversationMedia())
            resetConversationVolume()
            return
        }
        if (conversationRestoreJob?.isActive == true) return
        val generation = sessionId
        // Media-session Pause and AudioFlinger activity updates arrive separately.
        // Wait at most 250 ms, while keeping disconnect/wear/call cancellation effective.
        conversationRestoreJob = CoroutineScope(Dispatchers.Default).launch {
            repeat(5) { attempt ->
                delay(50)
                synchronized(this@L2CAPController) {
                    ensureActive()
                    if (sessionId != generation || conversationMedia !== media || conversationAwarenessActive) return@launch
                    if (canResumeConversationMedia() && attempt < 4 &&
                        (media.awaitingPause || audioManager?.isMusicActive == true)) return@synchronized
                    media.finish(canResumeConversationMedia())
                    resetConversationVolume()
                    return@launch
                }
            }
        }
    }

    private fun scheduleConversationTimeout() {
        conversationTimeout?.cancel()
        val generation = audioSessionId
        conversationTimeout = CoroutineScope(Dispatchers.Default).launch {
            delay(30000)
            synchronized(this@L2CAPController) {
                ensureActive()
                if (audioSessionId == generation) resetConversationVolume()
            }
        }
    }

    private fun resetConversationVolume() {
        // Interruptions release pause ownership without starting any player.
        conversationMedia?.finish(resume = false)
        conversationMedia = null
        conversationRecoveryWear = null
        conversationEndDuringRecovery = false
        conversationTimeout?.cancel()
        conversationTimeout = null
        conversationRestoreJob?.cancel()
        conversationRestoreJob = null
        runCatching { conversationVolume.reset(restore = conversationRouteIsSelected()) }
            .onFailure { Log.w(TAG, "Unable to restore conversation volume") }
        conversationRouteId = null
    }

    private fun smoothlyRestoreConversationVolume() {
        if (conversationRestoreJob?.isActive == true) return
        val generation = sessionId
        conversationRestoreJob = CoroutineScope(Dispatchers.Default).launch {
            while (true) {
                delay(50)
                val more = synchronized(this@L2CAPController) {
                    ensureActive()
                    if (sessionId != generation) false
                    else if (!conversationRouteIsSelected()) {
                        resetConversationVolume()
                        false
                    } else runCatching { conversationVolume.restoreStep() }
                        .onFailure { Log.w(TAG, "Unable to restore conversation volume") }.getOrDefault(false)
                }
                if (!more) return@launch
            }
        }
    }

    fun setRegularBatteryLevel(level: Int) {
        try {
            // A2dpService no longer owns mAdapterService on Android 17; it is kept
            // by the ConnectableProfile superclass and exposed through this method.
            val service = try {
                XposedHelpers.callMethod(mContext, "getAdapterService")
            } catch (_: Throwable) {
                XposedHelpers.getObjectField(mContext, "mAdapterService")
            }
            XposedHelpers.callMethod(service, "setBatteryLevel", mDevice, level, false)
        } catch (error: Throwable) {
            // Battery mirroring is cosmetic and must never take down Bluetooth.
            Log.e(TAG, "unable to mirror battery level to AdapterService", error)
        }
    }
}
