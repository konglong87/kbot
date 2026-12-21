package com.konglong.kbot.realtime

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame

/** Converts only already-approved, rate-limited screen JPEGs. No camera or MediaProjection permission. */
internal object ScreenVideo {
    private const val MAX_EDGE = 768
    private const val MIN_EDGE = 2
    fun decode(jpeg: ByteArray): VideoFrame? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        if (options.outWidth < MIN_EDGE || options.outHeight < MIN_EDGE || options.outMimeType != "image/jpeg") return null
        options.inJustDecodeBounds = false
        val edge = maxOf(options.outWidth, options.outHeight)
        while (edge / options.inSampleSize.coerceAtLeast(1) > MAX_EDGE) options.inSampleSize = 2 * options.inSampleSize.coerceAtLeast(1)
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return null
        return try { convert(bitmap) } finally { bitmap.recycle() }
    }

    private fun convert(bitmap: Bitmap): VideoFrame? {
        val w = bitmap.width and -2
        val h = bitmap.height and -2
        if (w < MIN_EDGE || h < MIN_EDGE) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val buffer = JavaI420Buffer.allocate(w, h)
        val y = buffer.dataY; val u = buffer.dataU; val v = buffer.dataV
        // Limited-range BT.601; one chroma sample per 2x2 block.
        for (row in 0 until h) for (col in 0 until w) {
            val c = pixels[row * w + col]
            val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
            y.put((((66*r + 129*g + 25*b + 128) shr 8) + 16).toByte())
            if ((row or col) and 1 == 0) {
                u.put((((-38*r - 74*g + 112*b + 128) shr 8) + 128).toByte())
                v.put((((112*r - 94*g - 18*b + 128) shr 8) + 128).toByte())
            }
        }
        return VideoFrame(buffer, 0, System.nanoTime())
    }
}
