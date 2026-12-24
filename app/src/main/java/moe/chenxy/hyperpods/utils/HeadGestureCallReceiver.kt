package moe.chenxy.hyperpods.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager
import android.util.Log
import moe.chenxy.hyperpods.utils.data.HyperPodsAction

/** Runs in the app process, where ANSWER_PHONE_CALLS can be granted at runtime. */
class HeadGestureCallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != HyperPodsAction.ACTION_CALL_GESTURE ||
            !HyperPodsBroadcasts.isTrusted(context, this, HyperPodsBroadcasts.BLUETOOTH)) return
        val gesture = intent.getStringExtra(HeadGestureCalls.EXTRA_CALL_GESTURE) ?: return
        if (gesture != HeadGestureCalls.GESTURE_ANSWER && gesture != HeadGestureCalls.GESTURE_REJECT) return
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return
        try {
            if (gesture == HeadGestureCalls.GESTURE_ANSWER) telecom.acceptRingingCall() else telecom.endCall()
        } catch (error: SecurityException) {
            Log.w("HyperPods", "Head gesture call control denied", error)
        }
    }
}