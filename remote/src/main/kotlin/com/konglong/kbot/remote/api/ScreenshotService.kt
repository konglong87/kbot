package com.konglong.kbot.remote.api

import com.konglong.kbot.core.screen.DisplayTarget
import com.konglong.kbot.core.screen.Screenshot
import com.konglong.kbot.core.screen.ScreenControllerFactory
import com.konglong.kbot.core.session.SessionRuntime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/** 把截图缩小成网页用的缩略图。Android 上用 Bitmap 实现，JVM 测试里原样返回。 */
fun interface ScreenshotScaler {
    fun scale(shot: Screenshot, maxWidth: Int): Screenshot
}

sealed interface ScreenResult {
    class Image(val mediaType: String, val bytes: ByteArray, val cached: Boolean) : ScreenResult
    /** [status] 是该回给网页的状态码。 */
    data class Unavailable(val status: Int, val message: String) : ScreenResult
}

/**
 * 虚拟屏画面。只给后台虚拟屏看，主屏（用户眼前的屏幕，可能有密码、聊天）不对外提供。
 * 同一块屏、同一个宽度在 [minIntervalMillis] 内只截一次，多个网页同时刷新也只会给手机增加一次截屏开销；
 * 同一块屏同一时间只有一个截屏在跑。
 */
class ScreenshotService(
    private val screens: ScreenControllerFactory,
    private val runtime: () -> SessionRuntime,
    private val scaler: ScreenshotScaler = ScreenshotScaler { shot, _ -> shot },
    private val clock: () -> Long = System::currentTimeMillis,
    private val minIntervalMillis: Long = 1500,
    private val captureTimeoutMillis: Long = 8000,
) {
    private class Cached(val atMillis: Long, val mediaType: String, val bytes: ByteArray)

    private val lock = Any()
    private val cache = HashMap<Pair<Int, Int>, Cached>()
    private val locks = HashMap<Int, Mutex>()

    suspend fun get(sessionId: String, maxWidth: Int): ScreenResult {
        val target = runtime().displayOf(sessionId)
            ?: return ScreenResult.Unavailable(404, "这个对话现在没有占用屏幕")
        if (target !is DisplayTarget.Virtual) return ScreenResult.Unavailable(403, "主屏是你正在用的屏幕，不提供远程画面")
        val width = bucket(maxWidth)
        val key = target.displayId to width

        fresh(key)?.let { return ScreenResult.Image(it.mediaType, it.bytes, cached = true) }
        val mutex = synchronized(lock) { locks.getOrPut(target.displayId) { Mutex() } }
        return mutex.withLock {
            // 等锁的时候别人可能已经截好了
            fresh(key)?.let { return@withLock ScreenResult.Image(it.mediaType, it.bytes, cached = true) }
            val shot = try {
                withTimeout(captureTimeoutMillis) { screens.create(target).screenshot() }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                return@withLock ScreenResult.Unavailable(503, "截屏超时")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return@withLock ScreenResult.Unavailable(503, "截屏失败")
            } ?: return@withLock ScreenResult.Unavailable(503, "暂时截不到这块屏")
            val scaled = scaler.scale(shot, width)
            synchronized(lock) { cache[key] = Cached(clock(), scaled.mediaType, scaled.bytes) }
            ScreenResult.Image(scaled.mediaType, scaled.bytes, cached = false)
        }
    }

    /** 屏被释放后清掉这块屏的缓存，避免一直占着内存。 */
    fun forget(displayId: Int) = synchronized(lock) {
        cache.keys.removeAll { it.first == displayId }
        locks.remove(displayId)
    }

    fun clear() = synchronized(lock) {
        cache.clear()
        locks.clear()
    }

    private fun fresh(key: Pair<Int, Int>): Cached? = synchronized(lock) {
        cache[key]?.takeIf { clock() - it.atMillis < minIntervalMillis }
    }

    companion object {
        /** 宽度归到几个固定档，缓存才有命中的机会。 */
        fun bucket(w: Int): Int = when {
            w <= 240 -> 240
            w <= 360 -> 360
            w <= 480 -> 480
            w <= 720 -> 720
            else -> 1080
        }
    }
}
