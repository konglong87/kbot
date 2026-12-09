package com.konglong.kbot.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [BotEntity::class, SessionEntity::class, MessageEntity::class, MemoryEntity::class, SkillEntity::class, AutomationEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class KbotDatabase : RoomDatabase() {
    abstract fun bots(): BotDao
    abstract fun sessions(): SessionDao
    abstract fun messages(): MessageDao
    abstract fun memories(): MemoryDao
    abstract fun skills(): SkillDao
    abstract fun automations(): AutomationDao

    companion object {
        const val NAME = "kbot.db"
    }
}
