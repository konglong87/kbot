package com.konglong.kbot.data.repo

import com.konglong.kbot.core.automation.Automation
import com.konglong.kbot.core.automation.AutomationRepository
import com.konglong.kbot.data.db.KbotDatabase
import kotlinx.coroutines.flow.Flow

/** W8 实现。构造函数不要改。 */
class RoomAutomationRepository(private val db: KbotDatabase) : AutomationRepository {
    override fun observeAll(): Flow<List<Automation>> = TODO("W8 实现")
    override fun observeByBot(botId: String): Flow<List<Automation>> = TODO("W8 实现")
    override suspend fun get(id: String): Automation? = TODO("W8 实现")
    override suspend fun listEnabled(): List<Automation> = TODO("W8 实现")
    override suspend fun upsert(automation: Automation): Unit = TODO("W8 实现")
    override suspend fun delete(id: String): Unit = TODO("W8 实现")
}
