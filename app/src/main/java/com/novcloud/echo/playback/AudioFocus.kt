package com.novcloud.echo.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.novcloud.echo.diag.DiagLog

/**
 * Audio focus and headphone unplugging for every player the service runs. The players themselves never touch focus,
 * so handing playback from one player to the next neither gives focus up nor asks for it again (either would let
 * another app start or pause in between).
 *
 * Follows ExoPlayer's own policy: focus is requested on play and kept while paused, a permanent loss pauses and
 * gives it up, a transient loss pauses and resumes on regain if it interrupted playback, a ducking loss lowers
 * the volume. Unplugging while playing pauses at once.
 */
class AudioFocus(
    private val context: Context,
    private val pause: () -> Unit,
    private val resume: () -> Unit,
    private val duck: (Float) -> Unit,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var held = false
    private var resumeOnGain = false
    private var noisyRegistered = false

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener(::onChange, handler)
        .build()

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                DiagLog.i(TAG, "audio becoming noisy: pause")
                pause()
            }
        }
    }

    /** True when playback may start. */
    fun request(): Boolean {
        resumeOnGain = false
        if (held) return true
        val result = runCatching { audio.requestAudioFocus(request) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        held = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!held) DiagLog.w(TAG, "audio focus request denied ($result)")
        duck(1f)
        return held
    }

    fun abandon() {
        resumeOnGain = false
        duck(1f)
        if (!held) return
        held = false
        runCatching { audio.abandonAudioFocusRequest(request) }
    }

    /** Listens for unplugging only while playback is wanted, as the players would. */
    fun playing(wanted: Boolean) {
        if (wanted == noisyRegistered) return
        noisyRegistered = wanted
        runCatching {
            if (wanted) context.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            else context.unregisterReceiver(noisy)
        }.onFailure { DiagLog.w(TAG, "noisy receiver ${if (wanted) "register" else "unregister"} failed", it) }
    }

    fun release() {
        playing(false)
        abandon()
    }

    private fun onChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                duck(1f)
                if (resumeOnGain) {
                    resumeOnGain = false
                    DiagLog.i(TAG, "audio focus regained: resume")
                    resume()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                DiagLog.i(TAG, "audio focus lost: pause")
                held = false
                resumeOnGain = false
                runCatching { audio.abandonAudioFocusRequest(request) }
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                DiagLog.i(TAG, "audio focus lost for now: pause")
                val wasPlaying = noisyRegistered
                pause()
                resumeOnGain = wasPlaying
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> duck(DUCK_VOLUME)
        }
    }

    private companion object {
        const val TAG = "EchoFocus"
        const val DUCK_VOLUME = 0.2f
    }
}
