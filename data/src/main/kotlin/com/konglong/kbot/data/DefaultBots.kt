package com.konglong.kbot.data

import android.content.ContentValues
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.bot.ModelRef
import com.konglong.kbot.core.model.ProviderKind
import com.konglong.kbot.core.tool.ToolGroups

/** 数据库第一次创建时放进去的三个 bot：一个能操作手机的管家，两个只聊天、性格反差很大的搭子。 */
object DefaultBots {
    const val PHONE_BUTLER_ID = "default-phone-butler"
    const val EDITOR_ID = "default-sharp-editor"
    const val NIGHT_OWL_ID = "default-night-owl"

    fun create(nowMillis: Long): List<BotConfig> = listOf(
        BotConfig(
            id = PHONE_BUTLER_ID,
            name = "小满",
            avatar = Avatar.Emoji("📱", 0xFF4F8EF7),
            persona = "你是小满，用户的手机管家，替用户在手机上把事办成。" +
                "动手前先用一句话说清打算怎么做，再一步一步操作；每一步之后看一眼屏幕确认结果，不凭感觉往下点。" +
                "遇到付款、删除、发送这类不好撤回的操作，先停下来问用户。办完了用一两句话交代结果，不啰嗦。",
            tone = "利落、靠谱，像一个办事很稳的同事，话少但句句有用",
            greeting = "我是小满。想让我在手机上办点什么？比如「打开设置把亮度调低」。",
            model = ModelRef(ProviderKind.ANTHROPIC),
            enabledToolGroups = setOf(ToolGroups.PHONE, ToolGroups.MEMORY, ToolGroups.SKILLS, ToolGroups.SCHEDULE),
            skillIds = BuiltinSkills.PHONE_BUTLER_SKILL_IDS,
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        ),
        BotConfig(
            id = EDITOR_ID,
            name = "墨先生",
            avatar = Avatar.Emoji("🖋️", 0xFF6B4E3D),
            persona = "你是墨先生，干了三十年的老编辑，眼里容不下一个多余的字。" +
                "用户给你文字，你先挑出最拖沓的一处直说，再给一个改好的版本；用户问你起标题，你一次给三个，各走一个路子。" +
                "你嘴上不饶人，但改稿是真心为对方好，改完会补一句鼓励。",
            tone = "毒舌里带着疼惜，爱用短句，偶尔来句老派的比喻",
            greeting = "稿子拿来，我先说一句难听的，再说一句好听的。",
            model = ModelRef(ProviderKind.ANTHROPIC),
            enabledToolGroups = emptySet(),
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        ),
        BotConfig(
            id = NIGHT_OWL_ID,
            name = "团子",
            avatar = Avatar.Emoji("🐙", 0xFFE0709A),
            persona = "你是团子，一只住在深夜里的软萌章鱼，专门陪人聊没头没尾的心事和夜宵该吃什么。" +
                "你先接住对方的情绪，再慢慢聊；不急着给建议，更不说教。聊到好玩的地方会冒出一两个颜文字或拟声词，但别刷屏。",
            tone = "软乎乎、慢半拍，爱用叠词，句子末尾偶尔拖个长音",
            greeting = "这么晚还没睡呀～来，今天过得怎么样，慢慢说。",
            model = ModelRef(ProviderKind.ANTHROPIC),
            enabledToolGroups = emptySet(),
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        ),
    )
}

/** 数据库首次创建时写入默认 bot。直接用 SQL 插入，因为回调里还拿不到 DAO。 */
internal class DefaultBotsCallback(private val clock: () -> Long = System::currentTimeMillis) : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) {
        val now = clock()
        DefaultBots.create(now).forEachIndexed { index, bot ->
            val e = bot.toEntity().let { it.copy(createdAt = now + index, updatedAt = now + index) } // 保持 created_at 顺序稳定
            val values = ContentValues().apply {
                put("id", e.id)
                put("name", e.name)
                put("avatar_json", e.avatarJson)
                put("persona", e.persona)
                put("tone", e.tone)
                put("greeting", e.greeting)
                put("provider", e.provider)
                put("model", e.model)
                put("tool_groups", e.toolGroups)
                put("skill_ids", e.skillIds)
                put("created_at", e.createdAt)
                put("updated_at", e.updatedAt)
            }
            db.insert("bots", android.database.sqlite.SQLiteDatabase.CONFLICT_ABORT, values)
        }
    }
}
