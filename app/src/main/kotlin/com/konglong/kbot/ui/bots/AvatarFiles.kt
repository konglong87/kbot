package com.konglong.kbot.ui.bots

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** 头像图片存在应用私有目录 files/avatars 下，用 [com.konglong.kbot.core.bot.Avatar.Image] 引用。 */
object AvatarFiles {
    private const val MAX_EDGE = 512

    /** 取最小的 2 的幂采样率，使缩小后的长边仍不小于 [target]。 */
    internal fun sampleSize(longEdge: Int, target: Int = MAX_EDGE): Int {
        var sample = 1
        while (longEdge / (sample * 2) >= target) sample *= 2
        return sample
    }

    /** 把相册里选的图片居中裁成方形、缩到合适大小存好，返回文件路径；读不出图片返回 null。在后台线程调用。 */
    fun import(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(max(bounds.outWidth, bounds.outHeight)) }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val side = min(decoded.width, decoded.height)
        val square = Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side)

        val dir = File(context.filesDir, "avatars").apply { mkdirs() }
        val file = File(dir, "${UUID.randomUUID()}.jpg")
        file.outputStream().use { square.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file.absolutePath
    }

    fun delete(path: String) {
        runCatching { File(path).delete() }
    }
}
