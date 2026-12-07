package com.makibaby.sleep.detection

import org.webrtc.VideoFrame
import kotlin.math.abs

/**
 * Lokalni detektor pokreta direktno nad WebRTC I420 Y (luminance) ravni.
 * Ne otvara drugu kameru (nema konflikta sa Camera2Capturer-om) i nastavlja rad kada je ekran ugašen.
 * Kompenzuje globalnu promenu osvetljenja kako paljenje lampe ne bi izazivalo lažne alarme.
 */
class MotionDetector(
    private val onMotionScore: (scorePercent: Int) -> Unit,
    private val onMotionAlert: (scorePercent: Int) -> Unit
) {
    private var previousGrid: IntArray? = null
    private var lastAlertTimeMs: Long = 0L
    private var lastAnalyzedMs: Long = 0L

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var sensitivity: Int = 50 // 1..100

    @Volatile
    var cooldownSeconds: Int = 20

    @Volatile
    var analysisIntervalMs: Long = 250L

    fun analyzeI420(i420: VideoFrame.I420Buffer) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (now - lastAnalyzedMs < analysisIntervalMs) return
        lastAnalyzedMs = now

        val buffer = i420.dataY
        val width = i420.width
        val height = i420.height
        val rowStride = i420.strideY

        val gridCols = 16
        val gridRows = 12
        val cellW = (width / gridCols).coerceAtLeast(1)
        val cellH = (height / gridRows).coerceAtLeast(1)
        val currentGrid = IntArray(gridCols * gridRows)

        var totalLuma = 0L
        for (gy in 0 until gridRows) {
            for (gx in 0 until gridCols) {
                val sampleX = gx * cellW + cellW / 2
                val sampleY = gy * cellH + cellH / 2
                val idx = sampleY * rowStride + sampleX
                val luma = if (idx < buffer.limit()) (buffer.get(idx).toInt() and 0xFF) else 0
                currentGrid[gy * gridCols + gx] = luma
                totalLuma += luma
            }
        }

        val prev = previousGrid
        previousGrid = currentGrid
        if (prev == null) return

        var prevSum = 0L
        for (v in prev) prevSum += v
        val globalDelta = ((totalLuma - prevSum) / currentGrid.size).toInt()

        var changedCells = 0
        val pixelDiffThreshold = (36 - (sensitivity * 0.24)).toInt().coerceIn(8, 35)
        for (i in currentGrid.indices) {
            val compensatedDiff = abs((currentGrid[i] - prev[i]) - globalDelta)
            if (compensatedDiff > pixelDiffThreshold) {
                changedCells++
            }
        }

        val motionPercent = ((changedCells * 100f) / currentGrid.size).toInt().coerceIn(0, 100)
        onMotionScore(motionPercent)

        val triggerPercent = (28 - (sensitivity * 0.2)).toInt().coerceIn(6, 28)
        if (motionPercent >= triggerPercent && (now - lastAlertTimeMs) >= cooldownSeconds * 1000L) {
            lastAlertTimeMs = now
            onMotionAlert(motionPercent)
        }
    }
}
