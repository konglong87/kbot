package com.konglong.kbot.core.agent

import com.konglong.kbot.core.model.ModelProvider

/** W1 实现：流式、工具调用、退避重试、步数上限、没进展就停。 */
class DefaultAgentRunner : AgentRunner {
    override suspend fun run(provider: ModelProvider, input: AgentRunInput, listener: AgentListener): AgentOutcome =
        TODO("W1 实现")
}
