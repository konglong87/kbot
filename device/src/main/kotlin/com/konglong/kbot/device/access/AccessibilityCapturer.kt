package com.konglong.kbot.device.access

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.ScreenCapturer
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.device.DeviceHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/** 无障碍 takeScreenshot（API 30+）：缩到长边不超过 [MAX_EDGE] 再转 JPEG，省流量也省模型的图片开销。 */
internal class AccessibilityCapturer : ScreenCapturer {

    override suspend fun capture(target: DisplayTarget): Screenshot? {
        val service = DeviceHub.service.value ?: return null
        val displayId = target.displayId
        var result = takeOnce(service, displayId)
        if (result is Raw.TooSoon) {
            // 系统限制截屏频率，约一秒一张
            delay(1100)
            result = takeOnce(service, displayId)
        }
        val raw = result as? Raw.Ok ?: return null
        return withContext(Dispatchers.Default) { encode(raw.bitmap) }
    }

    private sealed interface Raw {
        class Ok(val bitmap: Bitmap) : Raw
        data object TooSoon : Raw
        data object Failed : Raw
    }

    private suspend fun takeOnce(service: AccessibilityService, displayId: Int): Raw =
        suspendCancellableCoroutine { cont ->
            service.takeScreenshot(displayId, { it.run() }, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val bmp = try {
                        Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        buffer.close()
                    }
                    if (cont.isActive) cont.resume(if (bmp != null) Raw.Ok(bmp) else Raw.Failed)
                }

                override fun onFailure(errorCode: Int) {
                    val r = if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) Raw.TooSoon else Raw.Failed
                    if (cont.isActive) cont.resume(r)
                }
            })
        }

    private fun encode(src: Bitmap): Screenshot {
        val longest = maxOf(src.width, src.height)
        val scaled = if (longest > MAX_EDGE) {
            val k = MAX_EDGE.toFloat() / longest
            Bitmap.createScaledBitmap(src, (src.width * k).toInt().coerceAtLeast(1), (src.height * k).toInt().coerceAtLeast(1), true)
        } else src
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        val shot = Screenshot("image/jpeg", out.toByteArray(), scaled.width, scaled.height)
        if (scaled !== src) scaled.recycle()
        src.recycle()
        return shot
    }

    private companion object {
        const val MAX_EDGE = 1280
        const val JPEG_QUALITY = 80
    }
}
