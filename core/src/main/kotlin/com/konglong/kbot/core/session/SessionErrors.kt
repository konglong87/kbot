package com.konglong.kbot.core.session

import com.konglong.kbot.core.model.ModelException
import com.konglong.kbot.core.model.ProviderKind

/** 屏幕拿不到（比如建不了虚拟屏）。消息直接作为工具错误回给模型，也会被模型转述给用户，所以要写清楚。 */
class ScreenUnavailableException(message: String) : IllegalStateException(message)

internal fun providerDisplayName(kind: ProviderKind): String = when (kind) {
    ProviderKind.ANTHROPIC -> "Claude"
    ProviderKind.OPENAI -> "OpenAI"
    ProviderKind.OPENAI_COMPATIBLE -> "OpenAI 兼容接口"
    ProviderKind.FAKE -> "演示模型"
}

/** 把运行中的异常翻译成写进 lastError、给用户看的中文。 */
internal fun describeError(error: Throwable): String {
    if (error is ModelException) {
        val hint = when (error.kind) {
            ModelException.Kind.AUTH -> "API Key 无效或没有权限，请到设置里检查。"
            ModelException.Kind.RATE_LIMIT -> "请求太频繁被限流了，等一会儿再试。"
            ModelException.Kind.OVERLOADED -> "模型服务现在很忙，稍后再试。"
            ModelException.Kind.NETWORK -> "网络连接出了问题，请检查网络后重试。"
            ModelException.Kind.SERVER -> "模型服务出错了，稍后再试。"
            ModelException.Kind.CONTEXT_TOO_LONG -> "对话太长，超出了模型能处理的长度。可以新建一个会话继续。"
            ModelException.Kind.BAD_REQUEST -> "模型服务拒绝了这次请求。"
            ModelException.Kind.UNKNOWN -> "调用模型时出了意外。"
        }
        return "$hint（${error.message}）"
    }
    return "运行出错：${error.message ?: error.javaClass.simpleName}"
}
