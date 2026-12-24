package moe.chenxy.hyperpods.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import moe.chenxy.hyperpods.BuildConfig
import moe.chenxy.hyperpods.R
import moe.chenxy.hyperpods.utils.HyperPodsBroadcasts
import moe.chenxy.hyperpods.utils.DiagnosticsHistory
import moe.chenxy.hyperpods.utils.DiagnosticEvents
import moe.chenxy.hyperpods.utils.data.HyperPodsAction
import moe.chenxy.hyperpods.utils.data.HyperPodsPrefsKey as Key
import moe.chenxy.hyperpods.utils.PodsSettings
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Only fixed diagnostic fields are displayed/copied; no addresses, names, serials or keys. */
@Composable
fun ConnectionDiagnostics(snapshot: Bundle?, showLogs: Boolean = false, onOpenLogs: () -> Unit = {}) {
    val context = LocalContext.current
    val preferences = remember(context) { DiagnosticsHistory.preferences(context) }
    var history by remember(preferences) { mutableStateOf(DiagnosticsHistory.read(preferences)) }
    var events by remember(preferences) { mutableStateOf(DiagnosticsHistory.events(preferences)) }
    var moduleReport by remember { mutableStateOf("") }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            history = DiagnosticsHistory.read(preferences)
            events = DiagnosticsHistory.events(preferences)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        history = DiagnosticsHistory.read(preferences)
        events = DiagnosticsHistory.events(preferences)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val missingTime = stringResource(R.string.diagnostics_never)
    fun time(at: Long?): String = if (at != null && at > 0)
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(at)) else missingTime
    val received = snapshot?.getInt("received") ?: 0
    val stage = if (snapshot?.getBoolean("ready") == true) R.string.diagnostics_ready else when (snapshot?.getString("stage")) {
        "HANDSHAKE" -> R.string.diagnostics_handshake
        "FEATURES" -> R.string.diagnostics_features
        "STATUS" -> R.string.diagnostics_status
        else -> R.string.diagnostics_no_session
    }
    val connection = when (snapshot?.getString("connection")) {
        "connected" -> if (snapshot.getBoolean("ready")) R.string.dashboard_connected else R.string.diagnostics_control_syncing
        "connecting" -> R.string.diagnostics_connecting
        "failed" -> R.string.diagnostics_failed
        else -> R.string.diagnostics_no_session
    }
    @Composable
    fun settingNames(field: String): String = snapshot?.getStringArrayList(field).orEmpty()
        .filter { it in PodsSettings.identifiers }.map { stringResource(settingTitle(it)) }
        .joinToString("、").ifEmpty { stringResource(R.string.diagnostics_none) }
    @Composable
    fun permission(value: Int?): String = stringResource(when (value) {
        1 -> R.string.diagnostics_setting_enabled
        2 -> R.string.diagnostics_setting_disabled
        else -> R.string.diagnostics_never
    })
    val connectionFields = listOf(
        stringResource(R.string.diagnostics_audio) to stringResource(when {
            snapshot == null -> R.string.module_no_report
            snapshot.containsKey("audio") -> audioState(snapshot.getInt("audio", -1))
            snapshot.getString("connection") == "disconnected" -> R.string.diagnostics_no_session
            else -> R.string.diagnostics_audio_connected
        }),
        stringResource(R.string.diagnostics_connection) to stringResource(connection),
        stringResource(R.string.head_gestures_title) to stringResource(headGestureStatus(snapshot?.getString("head_gestures"))),
        stringResource(R.string.diagnostics_firmware) to snapshot?.getString("firmware").orEmpty().ifEmpty { missingTime },
        stringResource(R.string.diagnostics_ownership) to stringResource(when (snapshot?.getInt("owns_connection", -1)) {
            1 -> R.string.diagnostics_owned
            0 -> R.string.diagnostics_not_owned
            else -> R.string.diagnostics_never
        }),
        stringResource(R.string.diagnostics_head_packets) to (snapshot?.getInt("head_packets") ?: 0).toString(),
        stringResource(R.string.diagnostics_stage) to stringResource(stage),
        stringResource(R.string.diagnostics_packets) to received.toString(),
        stringResource(R.string.diagnostics_retries) to (snapshot?.getInt("retries") ?: 0).toString(),
        stringResource(R.string.diagnostics_last_packet) to time(snapshot?.getLong("last_packet_at")),
    )
    val dataFields = listOf(
        stringResource(R.string.diagnostics_battery) to (stringResource(when {
            snapshot?.getBoolean("battery") != true -> R.string.settings_reading
            snapshot.getString("connection") == "failed" -> R.string.diagnostics_retained
            else -> R.string.diagnostics_received
        }) + "\n" + time(snapshot?.getLong("battery_at"))),
        stringResource(R.string.diagnostics_wear) to (stringResource(when {
            snapshot?.getBoolean("wear") != true -> R.string.settings_reading
            snapshot.getString("connection") == "failed" -> R.string.diagnostics_retained
            else -> R.string.diagnostics_received
        }) + "\n" + time(snapshot?.getLong("wear_at"))),
        stringResource(R.string.diagnostics_information) to (stringResource(if (snapshot?.getBoolean("information") == true) R.string.diagnostics_received else R.string.settings_reading) + "\n" + time(snapshot?.getLong("information_at"))),
        stringResource(R.string.diagnostics_settings_time) to time(snapshot?.getLong("settings_at")),
        stringResource(R.string.diagnostics_left_update) to time(snapshot?.getLong("left_battery_at")),
        stringResource(R.string.diagnostics_right_update) to time(snapshot?.getLong("right_battery_at")),
        stringResource(R.string.diagnostics_case_update) to time(snapshot?.getLong("case_battery_at")),
        stringResource(R.string.diagnostics_wear_update) to time(snapshot?.getLong("wear_report_at")),
    )
    val settingFields = listOf(
        stringResource(R.string.diagnostics_missing_settings) to
            (snapshot?.takeIf { it.getBoolean("information") }?.getInt("missing_settings", -1)?.takeIf { it >= 0 }?.toString()
                ?: stringResource(R.string.diagnostics_model_unknown)),
        stringResource(R.string.diagnostics_missing_setting_names) to settingNames("missing_setting_keys"),
        stringResource(R.string.diagnostics_unconfirmed_settings) to settingNames("unconfirmed_settings"),
        stringResource(R.string.diagnostics_listening_mode) to stringResource(when (snapshot?.getInt("noise_mode_reported")) {
            1 -> R.string.off
            2 -> R.string.noise_cancellation_title
            3 -> R.string.transparency_title
            4 -> R.string.adaptive_title
            else -> R.string.diagnostics_never
        }),
        stringResource(R.string.diagnostics_single_anc_reported) to permission(snapshot?.getInt("single_anc_reported")),
        stringResource(R.string.diagnostics_single_anc_requested) to
            if (snapshot?.getInt("single_anc_requested") in 1..2) permission(snapshot?.getInt("single_anc_requested"))
            else stringResource(R.string.diagnostics_none),
        stringResource(R.string.diagnostics_single_anc_recoveries) to (snapshot?.getInt("single_anc_recoveries") ?: 0).toString(),
        stringResource(R.string.diagnostics_last_setting) to (stringResource(settingTitle(snapshot?.getString("setting_key"))) + "\n" + stringResource(settingStatus(snapshot?.getString("setting_status")))),
        stringResource(R.string.diagnostics_failure) to stringResource(when {
            snapshot == null -> R.string.module_no_report
            !snapshot.getString("failure").isNullOrEmpty() -> failureReason(snapshot.getString("failure"))
            !snapshot.getBoolean("ready") -> R.string.diagnostics_sync_pending
            else -> R.string.diagnostics_no_failure
        }),
    )
    val fields = connectionFields + dataFields + settingFields
    val historyFields = history?.let {
        listOf(
            stringResource(R.string.diagnostics_history) to time(it.getLong("recorded_at")),
            stringResource(R.string.diagnostics_failure) to stringResource(failureReason(it.getString("failure"))),
            stringResource(R.string.diagnostics_audio) to stringResource(audioState(it.getInt("audio", -1))),
            stringResource(R.string.diagnostics_stage) to stringResource(when (it.getString("stage")) {
                "HANDSHAKE" -> R.string.diagnostics_handshake
                "FEATURES" -> R.string.diagnostics_features
                "STATUS" -> R.string.diagnostics_status
                else -> R.string.diagnostics_no_session
            }),
            stringResource(R.string.diagnostics_packets) to it.getInt("received").toString(),
            stringResource(R.string.diagnostics_retries) to it.getInt("retries").toString(),
            stringResource(R.string.diagnostics_last_packet) to time(it.getLong("last_packet_at")),
            stringResource(R.string.diagnostics_last_setting) to stringResource(settingTitle(it.getString("setting_key"))),
        )
    }.orEmpty()
    val historyReport = historyFields.takeIf { it.isNotEmpty() }
        ?.joinToString("\n") { (label, value) -> "$label: $value" }
    val explanation = when {
        snapshot?.getString("recovery") == "recovering" -> R.string.control_recovering
        snapshot?.getString("recovery") == "failed" -> R.string.control_recovery_failed
        snapshot == null -> R.string.diagnostics_no_report
        snapshot.getBoolean("ready") -> R.string.diagnostics_ready
        snapshot.getString("failure").orEmpty().isNotEmpty() -> R.string.diagnostics_failed_summary
        received == 0 -> R.string.diagnostics_no_packets
        else -> R.string.diagnostics_incomplete
    }
    val timeline = events.map { event -> time(event.at) + " · " + eventSummary(event) }
        .joinToString("\n").ifEmpty { stringResource(R.string.diagnostics_no_events) }
    val report = "HyperPods ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_REVISION})\n" +
        (if (showLogs) "" else moduleReport + "\n\n" + fields.joinToString("\n") { (label, value) -> "$label: $value" }) +
        "\n\n" + (historyReport ?: context.getString(R.string.diagnostics_no_history)) + "\n\n" + timeline
    @Composable
    fun Section(title: String) {
        FidelityText(title, Modifier.padding(top = 24.dp, bottom = 8.dp), size = 13,
            color = Fidelity.muted(), weight = FontWeight.Medium)
    }
    @Composable
    fun Action(title: String, summary: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
        MinimalLink(title, summary, enabled = enabled, titleColor = Fidelity.accent(), onClick = onClick)
        FidelityDivider()
    }
    @Composable
    fun Actions() {
        Section(stringResource(R.string.diagnostics_actions))
        Column {
            if (!showLogs) {
                Action(title = stringResource(R.string.diagnostics_refresh), onClick = {
                    HyperPodsBroadcasts.send(context, Intent(HyperPodsAction.ACTION_PODS_DIAGNOSTICS_REQUEST), HyperPodsBroadcasts.BLUETOOTH)
                })
            }
            Action(title = stringResource(R.string.diagnostics_copy), onClick = {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("HyperPods", report))
                Toast.makeText(context, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show()
            })
            Action(title = stringResource(R.string.diagnostics_share), summary = stringResource(R.string.diagnostics_share_privacy), onClick = {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "HyperPods diagnostics")
                    putExtra(Intent.EXTRA_TEXT, report)
                }, context.getString(R.string.diagnostics_share)))
            })
        }
    }
    // Preserve every field and action while sharing one content inset.
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
        if (showLogs) {
            Section(stringResource(R.string.diagnostics_history))
            if (historyFields.isEmpty()) DiagnosticField(stringResource(R.string.diagnostics_no_history), "", stacked = true)
            else DiagnosticField(stringResource(failureReason(history?.getString("failure"))),
                historyFields.filterIndexed { index, _ -> index != 1 }
                    .joinToString("\n") { (label, value) -> "$label: $value" }, stacked = true)
            Section(stringResource(R.string.diagnostics_timeline))
            DiagnosticField(stringResource(R.string.diagnostics_log_count, events.size),
                if (events.isEmpty()) stringResource(R.string.diagnostics_no_events) else "", stacked = true)
            events.asReversed().forEach { event ->
                FidelityDivider()
                DiagnosticField(eventSummary(event), time(event.at), stacked = true)
            }
        } else {
            val overview = stringResource(R.string.diagnostics_overview)
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp).semantics { contentDescription = overview },
                verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(top = 8.dp).size(7.dp).background(
                    if (snapshot?.getBoolean("ready") == true) Fidelity.blue else Fidelity.muted(), CircleShape))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FidelityText(stringResource(explanation), size = 16, weight = FontWeight.SemiBold)
                    if (snapshot?.getBoolean("ready") == true && snapshot.getInt("audio", -1) == 2 && snapshot.getString("connection") == "connected")
                        FidelityText(stringResource(R.string.minimal_diagnostic_ready_summary), size = 12, color = Fidelity.muted())
                }
            }
            FidelityDivider()
            MinimalLink(stringResource(R.string.diagnostics_logs), stringResource(R.string.diagnostics_logs_summary), onClick = onOpenLogs)
            FidelityDivider()
            listOf(R.string.diagnostics_connection_group to connectionFields,
                R.string.diagnostics_settings_group to settingFields,
                R.string.diagnostics_data_group to dataFields).forEach { (title, entries) ->
                Section(stringResource(title))
                entries.forEach { (label, value) ->
                    DiagnosticField(label, value, stacked = value.contains('\n') || label in listOf(
                        stringResource(R.string.diagnostics_missing_setting_names), stringResource(R.string.diagnostics_unconfirmed_settings)))
                    FidelityDivider()
                }
            }
            Section(stringResource(R.string.module_self_check))
            ModuleSelfCheck { moduleReport = it }
        }
        Actions()
    }
}

@Composable
private fun eventSummary(event: DiagnosticEvents.Event): String = when (event.kind) {
    "connection" -> stringResource(R.string.diagnostics_connection) + ": " + stringResource(when (event.detail) {
        "connecting" -> R.string.diagnostics_connecting
        "connected" -> R.string.dashboard_connected
        "ready" -> R.string.diagnostics_ready
        "failed" -> R.string.diagnostics_failed
        else -> R.string.diagnostics_no_session
    })
    "audio" -> stringResource(R.string.diagnostics_audio) + ": " +
        stringResource(audioState(event.detail[0].digitToInt())) + " → " +
        stringResource(audioState(event.detail[2].digitToInt()))
    "retry" -> stringResource(R.string.diagnostics_control_retries) + ": " + event.detail
    "sync" -> stringResource(R.string.diagnostics_stage) + ": " + stringResource(when (event.detail) {
        "HANDSHAKE" -> R.string.diagnostics_handshake
        "FEATURES" -> R.string.diagnostics_features
        "STATUS" -> R.string.diagnostics_status
        "frame_probe" -> R.string.diagnostics_frame_probe
        "case_probe" -> R.string.diagnostics_case_probe
        else -> R.string.diagnostics_sync_requested
    })
    "role" -> stringResource(R.string.diagnostics_primary) + ": " + stringResource(
        if (event.detail == "left") R.string.dashboard_left else R.string.dashboard_right)
    "wear" -> stringResource(R.string.diagnostics_wear) + ": " + event.detail + " " + stringResource(R.string.diagnostics_wear_codes)
    "setting" -> stringResource(settingTitle(event.setting)) + ": " + stringResource(settingStatus(event.detail))
    else -> stringResource(failureReason(event.detail))
}

private fun failureReason(code: String?): Int = when (code) {
    "socket_create_failed" -> R.string.diagnostics_socket_create_failed
    "socket_connect_failed" -> R.string.diagnostics_socket_connect_failed
    "write_failed", "setting_write_failed" -> R.string.setting_write_failed
    "status_timeout" -> R.string.diagnostics_status_timeout
    "control_no_reply" -> R.string.diagnostics_control_no_reply
    "manual_probe_no_reply" -> R.string.diagnostics_manual_probe_no_reply
    "frame_probe_no_reply" -> R.string.diagnostics_frame_probe_no_reply
    "case_probe_no_reply" -> R.string.diagnostics_case_probe_no_reply
    "status_session_ended" -> R.string.diagnostics_session_ended
    "stream_closed" -> R.string.diagnostics_stream_closed
    "socket_disconnected" -> R.string.diagnostics_socket_disconnected
    "read_failed" -> R.string.diagnostics_read_failed
    "packet_processing_failed" -> R.string.diagnostics_packet_processing_failed
    "write_timeout" -> R.string.diagnostics_write_timeout
    "write_queue_full" -> R.string.diagnostics_write_queue_full
    "media_route_failed" -> R.string.diagnostics_media_route_failed
    "setting_timeout" -> R.string.setting_failed
    else -> R.string.diagnostics_no_failure
}

private fun audioState(state: Int): Int = when (state) {
    0 -> R.string.diagnostics_audio_disconnected
    1 -> R.string.diagnostics_connecting
    2 -> R.string.diagnostics_audio_connected
    3 -> R.string.diagnostics_audio_disconnecting
    else -> R.string.module_no_report
}

private fun settingStatus(status: String?): Int = when (status) {
    "sent" -> R.string.setting_sent
    "confirmed" -> R.string.setting_confirmed
    "reported" -> R.string.setting_reported
    "write_failed" -> R.string.setting_write_failed
    "timeout" -> R.string.setting_failed
    "invalid" -> R.string.setting_invalid
    else -> R.string.diagnostics_none
}

private fun settingTitle(key: String?): Int = when (key) {
    Key.SLEEP_DETECTION -> R.string.sleep_detection_title
    Key.PERSONLIZED_VOLUME -> R.string.personlized_volume_title
    Key.CONVERSATION_AWARENESS -> R.string.dashboard_conversation_title
    Key.MICROPHONE_MODE -> R.string.microphone
    Key.PRESS_SPEED -> R.string.control_press_speed
    Key.HOLD_DURATION -> R.string.control_hold_duration
    Key.SWIPE_SPEED -> R.string.control_swipe_speed
    Key.CHIME_VOLUME -> R.string.control_chime_volume
    Key.ADAPTIVE_AUDIO_LEVEL -> R.string.adaptive_audio_title
    Key.ALLOW_OFF_OPTION -> R.string.allow_off_title
    Key.SINGLE_POD_ANC -> R.string.noise_cancellation_single_airpod
    Key.ADJUST_VOLUME_BY_SWIPER -> R.string.adjust_volume_by_swiper_title
    Key.LISTENING_MODE_BYTE -> R.string.long_press_shared
    PodsSettings.NOISE_MODE -> R.string.dashboard_noise
    PodsSettings.RENAME -> R.string.rename_title
    PodsSettings.CUSTOM_EQ -> R.string.eq_title
    else -> R.string.diagnostics_none
}

internal fun headGestureStatus(state: String?): Int = when (state) {
    "disabled" -> R.string.head_gestures_disabled
    "unsupported" -> R.string.head_gestures_unsupported
    "unavailable" -> R.string.head_gestures_unavailable
    "waiting" -> R.string.head_gestures_waiting
    "not_worn" -> R.string.head_gestures_not_worn
    "tracking" -> R.string.head_gestures_tracking
    "starting" -> R.string.head_gestures_starting
    "no_data" -> R.string.head_gestures_no_data
    "timeout" -> R.string.head_gestures_timeout
    "write_failed" -> R.string.setting_write_failed
    "call_failed" -> R.string.head_gestures_call_failed
    "answer_sent" -> R.string.head_gestures_answer_sent
    "reject_sent" -> R.string.head_gestures_reject_sent
    else -> R.string.module_no_report
}
