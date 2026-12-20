package com.konglong.kbot.core.realtime

import java.security.MessageDigest

/** Rejects duplicate, oversized, malformed, or too-frequent JPEG frames before network serialization. */
class VisualFrameGate(
    private val minimumIntervalMs: Long = MIN_INTERVAL_MS,
    private val maximumBytes: Int = MAX_IMAGE_BYTES,
) {
    init { require(minimumIntervalMs >= 0 && maximumBytes > 4) }
    private var lastAt = Long.MIN_VALUE
    private var lastDigest: String? = null

    @Synchronized
    fun accept(jpeg: ByteArray, nowMs: Long): Boolean {
        if (jpeg.size !in MIN_JPEG_BYTES..maximumBytes || !isJpeg(jpeg)) return false
        val digest = MessageDigest.getInstance("SHA-256").digest(jpeg).joinToString("") { "%02x".format(it) }
        if (digest == lastDigest || (lastAt != Long.MIN_VALUE && nowMs - lastAt < minimumIntervalMs)) return false
        lastAt = nowMs
        lastDigest = digest
        return true
    }

    @Synchronized fun reset() { lastAt = Long.MIN_VALUE; lastDigest = null }
    private fun isJpeg(bytes: ByteArray) = bytes.size >= 4 &&
        bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
        bytes[bytes.lastIndex - 1] == 0xff.toByte() && bytes.last() == 0xd9.toByte()

    private companion object { const val MIN_INTERVAL_MS = 1_000L; const val MIN_JPEG_BYTES = 4; const val MAX_IMAGE_BYTES = 190 * 1024 }
}
