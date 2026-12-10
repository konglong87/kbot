package com.konglong.kbot.data.repo

import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.AutomationRepository
import com.konglong.kbot.core.automation.Trigger
import com.konglong.kbot.core.session.DisplayMode
import com.konglong.kbot.data.StoreJson
import com.konglong.kbot.data.db.AutomationEntity
import com.konglong.kbot.data.db.KbotDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** 自动任务的 Room 实现。触发条件存成 JSON；库里有读不出来的行（比如以后降级装旧版本）就跳过，不拖垮整个列表。 */
class RoomAutomationRepository(db: KbotDatabase) : AutomationRepository {
    private val dao = db.automations()

    override fun observeAll(): Flow<List<Automation>> = dao.observeAll().map { it.decodeAll() }

    override fun observeByBot(botId: String): Flow<List<Automation>> = dao.observeByBot(botId).map { it.decodeAll() }

    override suspend fun get(id: String): Automation? = dao.get(id)?.toDomainOrNull()

    override suspend fun listEnabled(): List<Automation> = dao.listEnabled().decodeAll()

    override suspend fun upsert(automation: Automation) = dao.upsert(automation.toEntity())

    override suspend fun delete(id: String) = dao.delete(id)

    private fun List<AutomationEntity>.decodeAll() = mapNotNull { it.toDomainOrNull() }
}

private fun Automation.toEntity() = AutomationEntity(
    id = id,
    botId = botId,
    title = title,
    prompt = prompt,
    triggerJson = StoreJson.encodeToString(Trigger.serializer(), trigger),
    sessionId = sessionId,
    displayMode = displayMode.name,
    enabled = enabled,
    lastRunAt = lastRunAtMillis,
    nextRunAt = nextRunAtMillis,
    createdAt = createdAtMillis,
    updatedAt = updatedAtMillis,
)

private fun AutomationEntity.toDomainOrNull(): Automation? {
    val trigger = try {
        StoreJson.decodeFromString(Trigger.serializer(), triggerJson)
    } catch (_: Exception) {
        return null
    }
    return Automation(
        id = id,
        botId = botId,
        title = title,
        prompt = prompt,
        trigger = trigger,
        sessionId = sessionId,
        displayMode = DisplayMode.entries.firstOrNull { it.name == displayMode } ?: DisplayMode.VIRTUAL,
        enabled = enabled,
        lastRunAtMillis = lastRunAt,
        nextRunAtMillis = nextRunAt,
        createdAtMillis = createdAt,
        updatedAtMillis = updatedAt,
    )
}
