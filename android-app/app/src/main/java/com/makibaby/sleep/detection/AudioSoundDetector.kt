package com.makibaby.sleep.detection

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

data class SoundAnalysisResult(
    val levelNormalized: Float, // 0.0f .. 1.0f
    val decibels: Float,
    val isThresholdExceeded: Boolean,
    val likelyCryingPattern: Boolean
)

/**
 * Lokalna analiza zvuka bez slanja audio zapisa na eksterne AI servise.
 * Koristi RMS jačinu signala i Goertzel analizu frekvencija plača (300–650 Hz).
 */
class AudioSoundDetector(
    private val onResult: (SoundAnalysisResult) -> Unit,
    private val onAlertTriggered: (likelyCrying: Boolean, levelPercent: Int) -> Unit
) {
    private var job: Job? = null
    private var lastAlertTimeMs: Long = 0L

    @Volatile
    var sensitivity: Int = 55 // 1..100

    @Volatile
    var cooldownSeconds: Int = 20

    @Volatile
    var alertsEnabled: Boolean = true

    @Volatile
    var cryHeuristicEnabled: Boolean = true

    @Volatile
    private var externalPlaybackActive: Boolean = false

    @Volatile
    private var externalPlaybackVolume: Float = 0f

    @Volatile
    private var externalPlaybackTailUntilMs: Long = 0L

    fun updateExternalPlayback(playing: Boolean, volume0to1: Float) {
        val wasPlaying = externalPlaybackActive
        externalPlaybackActive = playing
        externalPlaybackVolume = if (playing) volume0to1.coerceIn(0f, 1f) else 0f
        if (!playing && wasPlaying) {
            externalPlaybackTailUntilMs = System.currentTimeMillis() + 800L
        }
    }

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        val sampleRate = 16000
        val bufferSize = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        job = scope.launch(Dispatchers.Default) {
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return@launch
            }

            val samples = ShortArray(1024)
            var consecutiveAboveDuringPlayback = 0
            recorder.startRecording()

            try {
                while (isActive) {
                    val read = recorder.read(samples, 0, samples.size)
                    if (read > 0) {
                        var sumSquares = 0.0
                        for (i in 0 until read) {
                            val normalized = samples[i] / 32768.0
                            sumSquares += normalized * normalized
                        }
                        val rms = sqrt(sumSquares / read).toFloat()
                        val db = if (rms > 1e-6f) (20f * log10(rms)) else -90f
                        val levelNorm = ((db + 60f) / 60f).coerceIn(0f, 1f)

                        val now = System.currentTimeMillis()
                        val playbackMasking = externalPlaybackActive || now < externalPlaybackTailUntilMs
                        // Prag osetljivosti: veća osetljivost = niži prag okidanja; tokom uspavanke diže se podni prag da zvučnik kamere ne izaziva lažne alarme
                        val baseThreshold = 1.0f - (sensitivity / 115f)
                        val threshold = if (playbackMasking) {
                            (baseThreshold + 0.12f + (externalPlaybackVolume * 0.22f)).coerceAtMost(0.95f)
                        } else {
                            baseThreshold
                        }
                        val exceeded = levelNorm >= threshold

                        // Lokalna Goertzel procena osnovnog tona plača bebe (350 Hz - 550 Hz)
                        val cryEnergy = if (cryHeuristicEnabled && exceeded) {
                            val e400 = goertzelPower(samples, read, sampleRate, 400.0)
                            val e500 = goertzelPower(samples, read, sampleRate, 500.0)
                            val e150 = goertzelPower(samples, read, sampleRate, 150.0)
                            (e400 + e500) > (e150 * 2.2)
                        } else false

                        if (playbackMasking && exceeded) {
                            consecutiveAboveDuringPlayback++
                        } else {
                            consecutiveAboveDuringPlayback = 0
                        }

                        val alertConfirmed = exceeded && (!playbackMasking || consecutiveAboveDuringPlayback >= 2)

                        onResult(
                            SoundAnalysisResult(
                                levelNormalized = levelNorm,
                                decibels = db,
                                isThresholdExceeded = alertConfirmed,
                                likelyCryingPattern = cryEnergy
                            )
                        )

                        if (alertsEnabled && alertConfirmed && (now - lastAlertTimeMs) >= cooldownSeconds * 1000L) {
                            lastAlertTimeMs = now
                            onAlertTriggered(cryEnergy, (levelNorm * 100).toInt())
                        }
                    }
                }
            } finally {
                try {
                    recorder.stop()
                } catch (_: Exception) {
                }
                recorder.release()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun goertzelPower(samples: ShortArray, len: Int, sampleRate: Int, targetFreq: Double): Double {
        val k = (0.5 + (len * targetFreq) / sampleRate).toInt()
        val omega = (2.0 * PI * k) / len
        val coeff = 2.0 * cos(omega)
        var q0 = 0.0
        var q1 = 0.0
        var q2 = 0.0
        for (i in 0 until len) {
            q0 = coeff * q1 - q2 + (samples[i] / 32768.0)
            q2 = q1
            q1 = q0
        }
        return q1 * q1 + q2 * q2 - q1 * q2 * coeff
    }
}
