package moe.chenxy.hyperpods.utils

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.telephony.SubscriptionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

enum class HeadGestureMediaAction(val id: Int) {
    PLAY_PAUSE(0),
    NEXT(1),
    PREVIOUS(2),
    VOLUME_UP(3),
    VOLUME_DOWN(4);

    companion object {
        fun fromId(id: Int): HeadGestureMediaAction? = entries.firstOrNull { it.id == id }
    }
}

/** Runs in the scoped Bluetooth process, using its existing telephony permissions.
 * No root commands, dialer replacement, phone numbers or call records are needed.
 * The host's lock serializes receiver/timer callbacks with its socket lifecycle.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION") // Same accept/reject API as LibrePods; no default-dialer role takeover.
class HeadGestureCalls(private val context: Context, private val lock: Any, sharedStream: HeadTrackingStream? = null,
    private val onStateChanged: () -> Unit) {
    private enum class Mode { CALL, MEDIA }

    private val detector = HeadGestureDetector()
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private var manager: AACPManager? = null
    private val stream = sharedStream ?: HeadTrackingStream { start ->
        manager?.let { it.sendDataPacket(if (start) it.createAlternateStartHeadTrackingPacket()
            else it.createAlternateStopHeadTrackingPacket()) } == true
    }
    private var enabled = false
    private var supported = false
    private var worn = false
    private var mediaEnabled = false
    private var nodAction = HeadGestureMediaAction.PLAY_PAUSE.id
    private var shakeAction = HeadGestureMediaAction.NEXT.id
    private var previewActive = false
    private var mediaScreenOffPause = false
    private var screenOn = true
    private var registered = false
    private var tracking = false
    private var mode: Mode? = null
    private var handled = false
    private var receivedPose = false
    private var pendingMediaGesture: HeadGestureDetector.Gesture? = null
    private var pendingMediaAt = 0L
    private var timeout: Job? = null
    private var mediaFeedbackJob: Job? = null
    var state = "disabled"
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = synchronized(lock) {
            if (!registered) return@synchronized
            // These are system-protected actions. Read aggregate state afresh, not
            // per-SIM extras (or the phone number), and ignore duplicate broadcasts.
            if (intent?.action == Intent.ACTION_SCREEN_ON || intent?.action == Intent.ACTION_SCREEN_OFF) {
                if (!mediaScreenOffPause) return@synchronized
                screenOn = intent.action == Intent.ACTION_SCREEN_ON
                refresh()
                return@synchronized
            }
            if (intent?.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED) refresh()
        }
    }

    private fun available(): Boolean = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
        (context.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.MODIFY_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) &&
        context.getSystemService(TelephonyManager::class.java) != null && context.getSystemService(TelecomManager::class.java) != null &&
        context.getSystemService(SubscriptionManager::class.java) != null

    private fun mediaAvailable(): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
            context.getSystemService(TelephonyManager::class.java) != null

    private fun callState(): Int = runCatching {
        context.getSystemService(TelephonyManager::class.java)?.callState ?: TelephonyManager.CALL_STATE_IDLE
    }.getOrDefault(TelephonyManager.CALL_STATE_IDLE)

    private fun ringing(): Boolean = runCatching {
        val phone = context.getSystemService(TelephonyManager::class.java) ?: return@runCatching false
        if (phone.callState != TelephonyManager.CALL_STATE_RINGING) return@runCatching false
        // Aggregate state alone also includes some VoIP calls. Require an actual
        // ringing cellular subscription, checking both SIMs rather than the default.
        // Read only transient subscription IDs, never numbers, names or identifiers.
        context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty().any {
            phone.createForSubscriptionId(it.subscriptionId).callStateForSubscription == TelephonyManager.CALL_STATE_RINGING
        }
    }.getOrDefault(false)

    private fun state(value: String) {
        if (state == value) return
        state = value
        onStateChanged()
    }

    fun update(manager: AACPManager?, enabled: Boolean, supported: Boolean, worn: Boolean,
        mediaEnabled: Boolean = false, nodAction: Int = 0, shakeAction: Int = 1,
        previewActive: Boolean = false, mediaScreenOffPause: Boolean = false) {
        if (this.manager !== manager) {
            stop()
            handled = false
        }
        this.manager = manager
        this.enabled = enabled
        this.supported = supported
        this.worn = worn
        this.mediaEnabled = mediaEnabled
        this.nodAction = HeadGestureMediaAction.fromId(nodAction)?.id ?: HeadGestureMediaAction.PLAY_PAUSE.id
        this.shakeAction = HeadGestureMediaAction.fromId(shakeAction)?.id ?: HeadGestureMediaAction.NEXT.id
        this.previewActive = previewActive
        this.mediaScreenOffPause = mediaScreenOffPause
        if (mediaScreenOffPause) screenOn = powerManager?.isInteractive != false
        val callReady = enabled && available()
        val mediaReady = mediaEnabled && mediaAvailable()
        val unavailable = when {
            !enabled && !mediaEnabled -> "disabled"
            !supported -> "unsupported"
            manager == null -> "disconnected"
            !callReady && !mediaReady -> "unavailable"
            else -> null
        }
        if (unavailable != null) {
            close()
            state(unavailable)
            return
        }
        if (!registered) {
            try {
                context.registerReceiver(receiver, IntentFilter().apply {
                    addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }, Context.RECEIVER_EXPORTED)
                registered = true
            } catch (_: Exception) {
                state("unavailable")
                return
            }
        }
        refresh()
    }

    private fun refresh() {
        if (!worn) {
            stop()
            state("not_worn")
            return
        }
        if (ringing()) {
            if (enabled) {
                if (!available()) {
                    stop()
                    state("unavailable")
                    return
                }
                startCallCapture()
                return
            }
            stop()
            state(if (mediaEnabled) "in_call" else "waiting")
            return
        }
        handled = false
        if (callState() != TelephonyManager.CALL_STATE_IDLE) {
            stop()
            state(if (mediaEnabled) "in_call" else "waiting")
            return
        }
        if (mediaEnabled && mediaAvailable()) {
            if (mediaScreenOffPause && !screenOn) {
                stop()
                state("screen_off")
                return
            }
            if (previewActive || stream.currentOwner == HeadTrackingStream.Owner.PREVIEW) {
                stop()
                state("preview")
                return
            }
            startMediaCapture()
            return
        }
        stop()
        state(if (enabled && !available()) "unavailable" else "waiting")
    }

    private fun startCallCapture() {
        if (handled || tracking && mode == Mode.CALL) return
        if (!tracking) {
            if (!stream.acquire(HeadTrackingStream.Owner.CALL)) {
                handled = true // Do not retry on every battery/wear packet.
                state("write_failed")
                return
            }
            tracking = true
        }
        mode = Mode.CALL
        detector.reset()
        resetMediaConfirmation()
        receivedPose = false
        timeout?.cancel()
        timeout = CoroutineScope(Dispatchers.Default).launch {
            delay(5000)
            val noData = synchronized(lock) {
                ensureActive()
                if (tracking && mode == Mode.CALL && !receivedPose) {
                    handled = true
                    stop()
                    state("no_data")
                    true
                } else false
            }
            if (noData) return@launch
            delay(55000)
            synchronized(lock) {
                ensureActive()
                if (mode == Mode.CALL) {
                    handled = true
                    stop()
                    state("timeout")
                }
            }
        }
        state("starting")
    }

    private fun startMediaCapture() {
        if (tracking && mode == Mode.MEDIA) return
        if (!tracking) {
            if (stream.currentOwner == HeadTrackingStream.Owner.PREVIEW) {
                state("preview")
                return
            }
            if (!stream.acquire(HeadTrackingStream.Owner.CALL)) {
                state("write_failed")
                return
            }
            tracking = true
        }
        mode = Mode.MEDIA
        detector.reset()
        resetMediaConfirmation()
        receivedPose = false
        timeout?.cancel()
        timeout = CoroutineScope(Dispatchers.Default).launch {
            delay(5000)
            synchronized(lock) {
                ensureActive()
                if (tracking && mode == Mode.MEDIA && !receivedPose) state("no_data")
            }
        }
        state("starting")
    }

    fun onPacket(packet: ByteArray) {
        if (!tracking) return
        onMotion(HeadTrackingCodec.parseMotion(packet))
    }

    fun onMotion(motion: HeadTrackingCodec.Motion?, at: Long = SystemClock.elapsedRealtime()) {
        if (!tracking) return
        val currentMode = mode ?: return
        when (currentMode) {
            Mode.CALL -> if (!enabled || !supported || !worn || !ringing()) {
                refresh()
                return
            }
            Mode.MEDIA -> if (!mediaEnabled || !supported || !worn || previewActive ||
                (mediaScreenOffPause && !screenOn)) {
                refresh()
                return
            }
        }
        val orientation = HeadGestureDetector.orientation(motion) ?: return
        if (!receivedPose) {
            receivedPose = true
            state("tracking")
        }
        val gesture = detector.process(orientation, at) ?: return
        when (currentMode) {
            Mode.CALL -> handleCallGesture(gesture)
            Mode.MEDIA -> onMediaGesture(gesture)
        }
    }

    private fun handleCallGesture(gesture: HeadGestureDetector.Gesture) {
        handled = true // One decision at most for this ringing window.
        stop()
        if (!ringing()) {
            state("waiting") // Discard late gestures; do not act on an answered call.
            return
        }
        val result = runCatching {
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return@runCatching false
            if (gesture == HeadGestureDetector.Gesture.NOD) {
                telecom.acceptRingingCall()
                true // API is void: request sent, not proof the call was answered.
            } else telecom.endCall()
        }.getOrDefault(false)
        state(if (!result) "call_failed" else if (gesture == HeadGestureDetector.Gesture.NOD) "answer_sent" else "reject_sent")
    }

    internal fun onMediaGesture(gesture: HeadGestureDetector.Gesture) {
        if (!tracking || mode != Mode.MEDIA) return
        if (previewActive || callState() != TelephonyManager.CALL_STATE_IDLE ||
            (mediaScreenOffPause && !screenOn)) {
            refresh()
            return
        }
        val now = SystemClock.elapsedRealtime()
        val pending = pendingMediaGesture
        if (pending == gesture && now >= pendingMediaAt && now - pendingMediaAt <= 3000L) {
            pendingMediaGesture = null
            pendingMediaAt = 0L
            mediaFeedbackJob?.cancel()
            mediaFeedbackJob = null
            val action = mediaActionFor(gesture)?.id
            val success = action != null && runCatching { performMediaAction(action) }.getOrDefault(false)
            if (success) state("tracking") else feedbackState("media_failed", 1500L)
        } else {
            pendingMediaGesture = gesture
            pendingMediaAt = now
            feedbackState("media_confirm", 3000L)
        }
    }

    internal fun mediaActionFor(gesture: HeadGestureDetector.Gesture): HeadGestureMediaAction? =
        HeadGestureMediaAction.fromId(if (gesture == HeadGestureDetector.Gesture.NOD) nodAction else shakeAction)

    private fun performMediaAction(action: Int): Boolean = when (HeadGestureMediaAction.fromId(action)) {
        HeadGestureMediaAction.PLAY_PAUSE -> MediaControl.sendPlayPause()
        HeadGestureMediaAction.NEXT -> MediaControl.sendNext()
        HeadGestureMediaAction.PREVIOUS -> MediaControl.sendPrevious()
        HeadGestureMediaAction.VOLUME_UP -> MediaControl.volumeUp()
        HeadGestureMediaAction.VOLUME_DOWN -> MediaControl.volumeDown()
        null -> false
    }

    private fun feedbackState(value: String, holdMs: Long) {
        state(value)
        mediaFeedbackJob?.cancel()
        mediaFeedbackJob = CoroutineScope(Dispatchers.Default).launch {
            delay(holdMs)
            synchronized(lock) {
                ensureActive()
                if (tracking && mode == Mode.MEDIA) state("tracking")
            }
        }
    }

    private fun resetMediaConfirmation() {
        pendingMediaGesture = null
        pendingMediaAt = 0L
        mediaFeedbackJob?.cancel()
        mediaFeedbackJob = null
    }

    private fun stop() {
        timeout?.cancel()
        timeout = null
        if (tracking) stream.release(HeadTrackingStream.Owner.CALL)
        tracking = false
        mode = null
        detector.reset()
        resetMediaConfirmation()
    }

    fun close() {
        stop()
        if (registered) runCatching { context.unregisterReceiver(receiver) }
        registered = false
        manager = null
        handled = false
    }
}
