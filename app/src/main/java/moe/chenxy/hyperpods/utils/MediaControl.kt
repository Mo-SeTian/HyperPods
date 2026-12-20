/*
 * Copyright (C) 2021-2023 Matthias Urhahn
 *               2023 someone5678
 * SPDX-License-Identifier: GPL-3.0-or-later
 * License-Filename: LICENSE
 */
package moe.chenxy.hyperpods.utils

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@SuppressLint("StaticFieldLeak")
object MediaControl {
    var mContext: Context? = null
    private val audioManager: AudioManager?
        get() = mContext?.getSystemService(AudioManager::class.java)

    val isPlaying: Boolean?
        get() = audioManager?.isMusicActive

    @Synchronized
    fun sendPlay(): Boolean = sendKey(KeyEvent.KEYCODE_MEDIA_PLAY)

    @Synchronized
    fun sendPause(): Boolean = sendKey(KeyEvent.KEYCODE_MEDIA_PAUSE)

    @Synchronized
    fun sendPlayPause(): Boolean = if (isPlaying == true) sendPause() else sendPlay()

    @Synchronized
    fun sendNext(): Boolean = sendKey(KeyEvent.KEYCODE_MEDIA_NEXT)

    @Synchronized
    fun sendPrevious(): Boolean = sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    @Synchronized
    fun volumeUp(): Boolean = adjustVolume(AudioManager.ADJUST_RAISE)

    @Synchronized
    fun volumeDown(): Boolean = adjustVolume(AudioManager.ADJUST_LOWER)

    private fun sendKey(keyCode: Int): Boolean {
        val manager = audioManager ?: return false
        val eventTime = SystemClock.uptimeMillis()
        return runCatching {
            manager.dispatchMediaKeyEvent(
                KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0)
            )
            manager.dispatchMediaKeyEvent(
                KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0)
            )
            true
        }.getOrDefault(false)
    }

    private fun adjustVolume(direction: Int): Boolean {
        val manager = audioManager ?: return false
        return runCatching {
            manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
            true
        }.getOrDefault(false)
    }
}
