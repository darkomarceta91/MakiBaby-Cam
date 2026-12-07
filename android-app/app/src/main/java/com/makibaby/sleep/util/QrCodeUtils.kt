package com.makibaby.sleep.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject

data class PairingQrPayload(
    val roomName: String,
    val roomId: String = "",
    val deviceName: String,
    val signalingUrl: String = ""
)

object QrCodeUtils {

    fun encodePayload(payload: PairingQrPayload): String {
        return JSONObject().apply {
            put("app", "makibaby-sleep")
            put("v", 3)
            put("roomName", payload.roomName)
            if (payload.roomId.isNotBlank()) {
                put("roomId", payload.roomId)
            }
            put("deviceName", payload.deviceName)
            if (payload.signalingUrl.isNotBlank()) {
                put("signalingUrl", payload.signalingUrl)
            }
        }.toString()
    }

    fun decodePayload(raw: String): PairingQrPayload? {
        return try {
            val obj = JSONObject(raw)
            if (obj.optString("app") != "makibaby-sleep") return null
            val roomName = obj.optString("roomName", "").ifBlank { obj.optString("roomCode", "") }.trim()
            if (roomName.length < 3) return null
            PairingQrPayload(
                roomName = roomName,
                roomId = obj.optString("roomId", "").trim(),
                deviceName = obj.optString("deviceName", roomName).ifBlank { roomName },
                signalingUrl = obj.optString("signalingUrl", "").trim()
            )
        } catch (_: Exception) {
            null
        }
    }

    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bitmap.setPixel(x, y, if (matrix.get(x, y)) Color.parseColor("#0F172A") else Color.WHITE)
            }
        }
        return bitmap
    }
}
