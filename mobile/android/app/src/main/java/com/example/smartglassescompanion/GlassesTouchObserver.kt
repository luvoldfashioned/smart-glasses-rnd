package com.example.smartglassescompanion

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.view.KeyEvent

internal class GlassesTouchObserver(
    context: Context,
    private val onTouch: (String) -> Unit,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val focusRequest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
    } else {
        null
    }

    private val session = MediaSession(context, "W610Touch").apply {
        setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                .build()
        )
        setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                } ?: return false
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    onTouch(formatTouchKey(event.keyCode))
                }
                return true
            }
        })
    }

    fun start() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            audioManager.requestAudioFocus(focusRequest)
        }
        session.isActive = true
    }

    fun release() {
        session.isActive = false
        session.release()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }
}

private fun formatTouchKey(keyCode: Int): String = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_HEADSETHOOK -> "2회 탭 수신 (${KeyEvent.keyCodeToString(keyCode)})"
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "3회 탭 수신 (KEYCODE_MEDIA_PREVIOUS)"
    KeyEvent.KEYCODE_MEDIA_NEXT -> "길게 터치 수신 (KEYCODE_MEDIA_NEXT)"
    else -> "기타 키 수신 (${KeyEvent.keyCodeToString(keyCode)})"
}
