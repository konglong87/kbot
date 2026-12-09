package com.konglong.kbot.data

import android.content.Context
import androidx.room.Room
import com.konglong.kbot.core.repo.BotRepository
import com.konglong.kbot.core.repo.MessageRepository
import com.konglong.kbot.core.repo.SessionRepository
import com.konglong.kbot.data.db.KbotDatabase

/** :data 对外的入口，由 :app 的 AppContainer 构造。构造函数签名不要改。 */
class DataModule(context: Context) {
    val database: KbotDatabase = Room.databaseBuilder(context.applicationContext, KbotDatabase::class.java, KbotDatabase.NAME).build()

    val bots: BotRepository get() = TODO("W2 实现")
    val sessions: SessionRepository get() = TODO("W2 实现")
    val messages: MessageRepository get() = TODO("W2 实现")
}
