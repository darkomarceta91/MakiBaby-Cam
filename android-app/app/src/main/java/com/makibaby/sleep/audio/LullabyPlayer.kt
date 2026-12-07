package com.makibaby.sleep.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

data class LullabyTrack(
    val id: String,
    val title: String,
    val subtitle: String
)

data class LullabyPlaybackState(
    val trackId: String = "lullaby_brahms",
    val trackTitle: String = "Uspavanka (Muzička kutija)",
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val volume: Float = 0.45f,
    val timerMinutes: Int = 15,
    val remainingSeconds: Int = 0
)

/**
 * Lokalni generator uspavanki i umirujućih zvukova bez eksternih fajlova, reklama ili autorski zaštićene muzike.
 * Koristi AudioTrack PCM sintezu i automatski se zaustavlja po isteku tajmera.
 */
class LullabyPlayer(
    private val scope: CoroutineScope
) {
    companion object {
        val TRACKS = listOf(
            LullabyTrack("lullaby_brahms", "Nežna uspavanka", "Muzička kutija · blagi tonovi"),
            LullabyTrack("lullaby_stars", "Zvezdana noć", "Spori harmonični akordi"),
            LullabyTrack("white_noise", "Topli beli šum", "Umirujući ujednačeni zvuk"),
            LullabyTrack("soft_rain", "Tiha kiša", "Nežan šum kiše za spavanje")
        )
        private const val SAMPLE_RATE = 22050
        private val BRAHMS_NOTES = intArrayOf(
            64, 64, 67, 0,
            64, 64, 67, 0,
            64, 67, 72, 71, 69, 69, 67, 0,
            62, 64, 65, 62, 62, 64, 65, 0,
            62, 65, 71, 69, 67, 71, 72, 0
        )
        private val STARS_NOTES = intArrayOf(
            60, 60, 67, 67, 69, 69, 67, 0,
            65, 65, 64, 64, 62, 62, 60, 0,
            67, 67, 65, 65, 64, 64, 62, 0,
            67, 67, 65, 65, 64, 64, 62, 0
        )
    }

    private val _state = MutableStateFlow(LullabyPlaybackState())
    val state = _state.asStateFlow()

    private var playJob: Job? = null
    private var timerJob: Job? = null

    @Volatile
    private var currentVolume: Float = 0.45f

    @Volatile
    private var pausedFlag: Boolean = false

    fun play(trackId: String = _state.value.trackId, volume: Float = _state.value.volume, timerMinutes: Int = _state.value.timerMinutes) {
        val track = TRACKS.firstOrNull { it.id == trackId } ?: TRACKS.first()
        val safeVol = volume.coerceIn(0f, 1f)
        val safeTimer = timerMinutes.coerceIn(0, 120)
        currentVolume = safeVol
        pausedFlag = false

        stopInternal(resetTimer = true)

        _state.value = LullabyPlaybackState(
            trackId = track.id,
            trackTitle = track.title,
            isPlaying = true,
            isPaused = false,
            volume = safeVol,
            timerMinutes = safeTimer,
            remainingSeconds = if (safeTimer > 0) safeTimer * 60 else 0
        )

        startTimerIfNeeded(safeTimer)

        playJob = scope.launch(Dispatchers.Default) {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
                audioTrack.release()
                _state.value = _state.value.copy(isPlaying = false, isPaused = false, remainingSeconds = 0)
                return@launch
            }

            audioTrack.play()
            val chunk = ShortArray(1024)
            var sampleIndex = 0L
            var lpState = 0.0
            var lpState2 = 0.0
            var rainEnv = 0.5

            try {
                while (isActive) {
                    if (pausedFlag) {
                        delay(120L)
                        continue
                    }
                    val vol = currentVolume.toDouble()
                    for (i in chunk.indices) {
                        val tSec = sampleIndex.toDouble() / SAMPLE_RATE.toDouble()
                        val rawSample = when (track.id) {
                            "lullaby_brahms" -> synthMelodySample(tSec, BRAHMS_NOTES, 0.58)
                            "lullaby_stars" -> synthMelodySample(tSec, STARS_NOTES, 0.72)
                            "white_noise" -> {
                                val white = Random.nextDouble(-1.0, 1.0)
                                lpState += 0.14 * (white - lpState)
                                lpState * 0.55
                            }
                            else -> {
                                val white = Random.nextDouble(-1.0, 1.0)
                                lpState += 0.10 * (white - lpState)
                                lpState2 += 0.04 * (lpState - lpState2)
                                rainEnv = 0.72 + 0.28 * sin(2.0 * PI * 0.16 * tSec)
                                lpState2 * rainEnv * 0.65
                            }
                        }
                        val scaled = (rawSample * vol * 18000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        chunk[i] = scaled.toShort()
                        sampleIndex++
                    }
                    audioTrack.write(chunk, 0, chunk.size)
                }
            } finally {
                runCatching { audioTrack.pause() }
                runCatching { audioTrack.flush() }
                runCatching { audioTrack.stop() }
                runCatching { audioTrack.release() }
            }
        }
    }

    fun pause() {
        if (!_state.value.isPlaying) return
        pausedFlag = true
        _state.value = _state.value.copy(isPaused = true)
    }

    fun resume() {
        if (!_state.value.isPlaying) {
            play()
            return
        }
        pausedFlag = false
        _state.value = _state.value.copy(isPaused = false)
    }

    fun setVolume(volume: Float) {
        val safe = volume.coerceIn(0f, 1f)
        currentVolume = safe
        _state.value = _state.value.copy(volume = safe)
    }

    fun setTimerMinutes(minutes: Int) {
        val safe = minutes.coerceIn(0, 120)
        _state.value = _state.value.copy(
            timerMinutes = safe,
            remainingSeconds = if (_state.value.isPlaying && safe > 0) safe * 60 else 0
        )
        if (_state.value.isPlaying) {
            timerJob?.cancel()
            startTimerIfNeeded(safe)
        }
    }

    fun stop() {
        stopInternal(resetTimer = true)
        _state.value = _state.value.copy(
            isPlaying = false,
            isPaused = false,
            remainingSeconds = 0
        )
    }

    private fun stopInternal(resetTimer: Boolean) {
        playJob?.cancel()
        playJob = null
        if (resetTimer) {
            timerJob?.cancel()
            timerJob = null
        }
    }

    private fun startTimerIfNeeded(minutes: Int) {
        timerJob?.cancel()
        if (minutes <= 0) return
        timerJob = scope.launch {
            var remaining = minutes * 60
            while (isActive && remaining > 0) {
                delay(1000L)
                if (!pausedFlag) {
                    remaining--
                    _state.value = _state.value.copy(remainingSeconds = remaining)
                }
            }
            if (isActive && remaining <= 0) {
                stop()
            }
        }
    }

    private fun synthMelodySample(tSec: Double, notes: IntArray, noteDurationSec: Double): Double {
        val totalNotes = notes.size
        val stepIndex = (tSec / noteDurationSec).toInt() % totalNotes
        val noteLocalT = tSec % noteDurationSec
        val midi = notes[stepIndex]
        if (midi <= 0) return 0.0
        val freq = 440.0 * 2.0.pow((midi - 69) / 12.0)
        val attack = (noteLocalT / 0.025).coerceIn(0.0, 1.0)
        val decay = exp(-3.4 * noteLocalT)
        val fundamental = sin(2.0 * PI * freq * noteLocalT)
        val softHarmonic = 0.22 * sin(2.0 * PI * (freq * 2.0) * noteLocalT)
        return (fundamental + softHarmonic) * attack * decay * 0.65
    }
}

