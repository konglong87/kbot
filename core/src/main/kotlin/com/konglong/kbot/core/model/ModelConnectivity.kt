package com.konglong.kbot.core.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout

sealed interface ConnectivityResult {
    val elapsedMs: Long
    data class Success(override val elapsedMs: Long, val model: String) : ConnectivityResult
    data class Failure(override val elapsedMs: Long, val category: Category, val message: String) : ConnectivityResult
    enum class Category { AUTH, NETWORK, TIMEOUT, BAD_REQUEST, SERVER, UNKNOWN }
}

/** Minimal no-tool, no-image probe shared by settings and diagnostics. */
class ModelConnectivityChecker(
    private val factory: ModelProviderFactory,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 12_000,
) {
    suspend fun check(config: ProviderConfig): ConnectivityResult {
        val started = clock()
        return try {
            withTimeout(timeoutMs) {
                var completed = false
                factory.create(config).stream(
                    ModelRequest(config.defaultModel, "You are a connectivity probe. Reply with one short word.", listOf(ChatMessage.user("ping")), maxTokens = 4),
                ).collect { event -> if (event is ModelStreamEvent.Completed) completed = true }
                if (!completed) throw ModelException(ModelException.Kind.NETWORK, "响应没有正常结束")
            }
            ConnectivityResult.Success(clock() - started, config.defaultModel)
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // 它也是 CancellationException，要先接住，否则会被当成用户取消
            ConnectivityResult.Failure(clock() - started, ConnectivityResult.Category.TIMEOUT, "连接超时")
        } catch (e: CancellationException) { throw e }
        catch (e: ModelException) { ConnectivityResult.Failure(clock() - started, e.kind.toCategory(), e.message ?: "模型请求失败") }
        catch (e: Exception) { ConnectivityResult.Failure(clock() - started, ConnectivityResult.Category.UNKNOWN, e.message ?: "未知错误") }
    }
}

private fun ModelException.Kind.toCategory() = when (this) {
    ModelException.Kind.AUTH -> ConnectivityResult.Category.AUTH
    ModelException.Kind.NETWORK -> ConnectivityResult.Category.NETWORK
    ModelException.Kind.BAD_REQUEST, ModelException.Kind.CONTEXT_TOO_LONG -> ConnectivityResult.Category.BAD_REQUEST
    ModelException.Kind.SERVER, ModelException.Kind.RATE_LIMIT, ModelException.Kind.OVERLOADED -> ConnectivityResult.Category.SERVER
    ModelException.Kind.UNKNOWN -> ConnectivityResult.Category.UNKNOWN
}
