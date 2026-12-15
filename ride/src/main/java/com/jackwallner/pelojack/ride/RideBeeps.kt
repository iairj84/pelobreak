package com.jackwallner.pelojack.ride

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.jackwallner.pelojack.profile.Settings
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The countdown sounds before the next segment: quiet short beeps, or a soft spoken voice for
 * riders who pick one in Settings. Both play through the media stream so they mix with whatever
 * music is on, and neither asks for audio focus.
 */
class RideBeeps(private val context: Context? = null) {

    private val main = Handler(Looper.getMainLooper())
    private var playing: AudioTrack? = null
    private var release: Runnable? = null
    private val sounds = mutableMapOf<Pair<String, String>, Int>()
    private val ready = mutableSetOf<Int>()

    private val pool: SoundPool? = context?.let { ctx ->
        runCatching {
            SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
                .also { pool ->
                    pool.setOnLoadCompleteListener { _, sampleId, status ->
                        if (status == 0) ready += sampleId
                    }
                    for (voice in Settings.COUNTDOWN_VOICES) {
                        for (word in WORDS) {
                            val id = ctx.resources.getIdentifier("voice_${voice}_${word}", "raw", ctx.packageName)
                            if (id != 0) sounds[voice to word] = pool.load(ctx, id, 1)
                        }
                    }
                }
        }.getOrNull()
    }

    /** Short beep for a second marker, or one long beep at the last second. */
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

    /**
     * Speaks one countdown number for [voice] at [second] (5 down to 1). Returns false when the
     * clip is not ready, so the caller can fall back to the beeps.
     */
    fun playWord(voice: String, second: Int, gain: Float): Boolean {
        val word = WORDS.getOrNull(5 - second) ?: return false
        val soundPool = pool ?: return false
        val sound = sounds[voice to word] ?: return false
        if (sound !in ready) return false
        val level = gain.coerceIn(0f, 1f)
        val played = runCatching { soundPool.play(sound, level, level, 1, 0, 1f) }.getOrDefault(0)
        return played != 0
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
        val WORDS = listOf("five", "four", "three", "two", "one")
    }
}
