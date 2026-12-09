package com.konglong.kbot.data

import android.content.Context
import androidx.room.Room
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.core.automation.AutomationRepository
import com.konglong.kbot.core.memory.MemoryRepository
import com.konglong.kbot.core.skill.SkillRepository
import com.konglong.kbot.data.db.ALL_MIGRATIONS
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.repo.RoomAutomationRepository
import com.konglong.kbot.data.repo.RoomMemoryRepository
import com.konglong.kbot.data.repo.RoomSkillRepository
import com.konglong.kbot.data.repo.RoomBotRepository
import com.konglong.kbot.data.repo.RoomMessageRepository
import com.konglong.kbot.data.repo.RoomSessionRepository

/** :data 对外的入口，由 :app 的 AppContainer 构造。构造函数签名不要改。 */
class DataModule(context: Context) {
    val database: KbotDatabase = Room.databaseBuilder(context.applicationContext, KbotDatabase::class.java, KbotDatabase.NAME)
        .addCallback(DefaultBotsCallback())
        .addMigrations(*ALL_MIGRATIONS)
        .build()

    val bots: BotRepository by lazy { RoomBotRepository(database) }
    val sessions: SessionRepository by lazy { RoomSessionRepository(database) }
    val messages: MessageRepository by lazy { RoomMessageRepository(database) }
    val memories: MemoryRepository by lazy { RoomMemoryRepository(database) }
    val skills: SkillRepository by lazy { RoomSkillRepository(database) }
    val automations: AutomationRepository by lazy { RoomAutomationRepository(database) }
}
