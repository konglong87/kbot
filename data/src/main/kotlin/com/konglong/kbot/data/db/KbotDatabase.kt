package com.konglong.kbot.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [BotEntity::class, SessionEntity::class, MessageEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class KbotDatabase : RoomDatabase() {
    abstract fun bots(): BotDao
    abstract fun sessions(): SessionDao
    abstract fun messages(): MessageDao

    companion object {
        const val NAME = "kbot.db"
    }
}
