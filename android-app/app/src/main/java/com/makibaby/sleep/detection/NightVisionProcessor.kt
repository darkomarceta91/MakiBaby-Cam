package com.makibaby.sleep.detection

import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame

/**
 * Softversko pojačanje vidljivosti u uslovima slabog osvetljenja direktno na Y-ravni WebRTC frejma.
 * Napomena: Ovo je softverski noćni režim; ne predstavlja hardverski infracrveni senzor.
 */
object NightVisionProcessor {

    private val gammaLut = IntArray(256) { y ->
        val norm = y / 255.0
        val boosted = (Math.pow(norm, 0.58) * 255.0 + 14.0).toInt()
        boosted.coerceIn(0, 255)
    }

    fun enhanceI420Frame(src: VideoFrame.I420Buffer, rotation: Int, timestampNs: Long): VideoFrame {
        val width = src.width
        val height = src.height
        val dst = JavaI420Buffer.allocate(width, height)

        val srcY = src.dataY
        val dstY = dst.dataY
        val srcStrideY = src.strideY
        val dstStrideY = dst.strideY

        for (row in 0 until height) {
            val sRow = row * srcStrideY
            val dRow = row * dstStrideY
            for (col in 0 until width) {
                val yVal = srcY.get(sRow + col).toInt() and 0xFF
                dstY.put(dRow + col, gammaLut[yVal].toByte())
            }
        }

        // Blago smanjenje hrominanse (desaturacija ka neutralnom noćnom tonu)
        val chromaH = (height + 1) / 2
        val chromaW = (width + 1) / 2
        desaturatePlane(src.dataU, src.strideU, dst.dataU, dst.strideU, chromaW, chromaH)
        desaturatePlane(src.dataV, src.strideV, dst.dataV, dst.strideV, chromaW, chromaH)

        return VideoFrame(dst, rotation, timestampNs)
    }

    private fun desaturatePlane(
        src: java.nio.ByteBuffer,
        srcStride: Int,
        dst: java.nio.ByteBuffer,
        dstStride: Int,
        w: Int,
        h: Int
    ) {
        for (row in 0 until h) {
            val sRow = row * srcStride
            val dRow = row * dstStride
            for (col in 0 until w) {
                val raw = src.get(sRow + col).toInt() and 0xFF
                val muted = 128 + ((raw - 128) / 3)
                dst.put(dRow + col, muted.coerceIn(0, 255).toByte())
            }
        }
    }
}
