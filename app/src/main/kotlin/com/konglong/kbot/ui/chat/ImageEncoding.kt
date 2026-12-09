package com.konglong.kbot.ui.chat

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import com.konglong.kbot.core.model.ContentBlock
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.max
import kotlin.math.roundToInt

/** 发给模型的图片，长边最多这么多像素。 */
const val MAX_IMAGE_EDGE = 1568
private const val JPEG_QUALITY = 85

/** 把 [width]×[height] 等比缩到长边不超过 [maxEdge]；本来就小的不放大。 */
fun scaledSize(width: Int, height: Int, maxEdge: Int = MAX_IMAGE_EDGE): Pair<Int, Int> {
    val longest = max(width, height)
    if (longest <= maxEdge) return width to height
    val ratio = maxEdge.toDouble() / longest
    return max(1, (width * ratio).roundToInt()) to max(1, (height * ratio).roundToInt())
}

/**
 * 读系统照片选择器给的图片：按 EXIF 摆正、缩到长边 ≤ [MAX_IMAGE_EDGE]、转 JPEG、Base64。
 * 是阻塞调用，要放到后台线程。读不了（不是图片、没权限）时返回 null。
 */
fun encodePickedImage(resolver: ContentResolver, uri: Uri): ContentBlock.Image? = try {
    val source = ImageDecoder.createSource(resolver, uri)
    val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (w, h) = scaledSize(info.size.width, info.size.height)
        if (w != info.size.width) decoder.setTargetSize(w, h)
    }
    // JPEG 没有透明通道：带透明的图先铺白底，免得变黑
    val flat = if (decoded.hasAlpha()) {
        Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(decoded, 0f, 0f, null) }
        }
    } else decoded
    val bytes = ByteArrayOutputStream().use { out ->
        flat.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        out.toByteArray()
    }
    ContentBlock.Image("image/jpeg", Base64.getEncoder().encodeToString(bytes))
} catch (_: Exception) {
    null
}
