package com.jackwallner.pelojack.ride

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The countdown beeps before the next segment: quiet short beeps at five, four, three and two
 * seconds left, then one long beep at one second. It plays through the media stream so it mixes
 * with whatever music is on, and it never asks for audio focus.
 */
class RideBeeps {

    private val main = Handler(Looper.getMainLooper())
    private var playing: AudioTrack? = null
    private var release: Runnable? = null

    /** A short beep for each second marker, or one long beep at the last second. */
    fun play(long: Boolean) {
        runCatching {
            stop()
            val durationMs = if (long) 900 else 120
            val track = build(durationMs)
            playing = track
            track.play()
            val task = Runnable { if (playing === track) stop() }
            release = task
            main.postDelayed(task, durationMs + 80L)
        }.onFailure {
            Log.w("Pelojack", "Countdown beep could not play: ${it.message}")
        }
    }

    private fun stop() {
        release?.let(main::removeCallbacks)
        release = null
        playing?.let { track ->
            runCatching { if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop() }
            runCatching { track.release() }
        }
        playing = null
    }

    private fun build(durationMs: Int): AudioTrack {
        val rate = 22050
        val count = rate * durationMs / 1000
        val samples = ShortArray(count)
        val fade = (rate * 0.008).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val t = i.toDouble() / rate
            val edge = min(1.0, min(i.toDouble() / fade, (count - 1 - i).toDouble() / fade))
            samples[i] = (sin(2 * PI * 880.0 * t) * AMPLITUDE * edge * Short.MAX_VALUE).toInt().toShort()
        }
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(count * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
            .also { it.write(samples, 0, count) }
    }

    private companion object {
        const val AMPLITUDE = 0.22
    }
}
