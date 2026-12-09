package com.konglong.kbot.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * bot 表。[avatarJson] 是 [com.konglong.kbot.core.bot.Avatar] 的 JSON；
 * [toolGroups] 是逗号分隔的工具组名。
 */
@Entity(tableName = "bots")
data class BotEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "avatar_json") val avatarJson: String,
    val persona: String,
    val tone: String,
    val greeting: String,
    val provider: String,
    val model: String?,
    @ColumnInfo(name = "tool_groups") val toolGroups: String,
    /** 挂着的技能 id，逗号分隔。v2 加入。 */
    @ColumnInfo(name = "skill_ids", defaultValue = "") val skillIds: String = "",
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** session 表。删 bot 时连带删掉它的 session。[state]、[displayMode] 存枚举名。 */
@Entity(
    tableName = "sessions",
    foreignKeys = [ForeignKey(entity = BotEntity::class, parentColumns = ["id"], childColumns = ["bot_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bot_id"), Index("pinned", "updated_at")],
)
data class SessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "bot_id") val botId: String,
    val title: String,
    val state: String,
    @ColumnInfo(name = "display_mode") val displayMode: String,
    val pinned: Boolean,
    val archived: Boolean,
    @ColumnInfo(name = "last_preview") val lastPreview: String,
    @ColumnInfo(name = "last_error") val lastError: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * 消息表。[contentJson] 是 List<[com.konglong.kbot.core.model.ContentBlock]> 的 JSON，[role] 存枚举名。
 * 图片以 Base64 存在 JSON 里；之后图片多了再挪到文件。
 */
@Entity(
    tableName = "messages",
    foreignKeys = [ForeignKey(entity = SessionEntity::class, parentColumns = ["id"], childColumns = ["session_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["session_id", "seq"], unique = true)],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val seq: Long,
    val role: String,
    @ColumnInfo(name = "content_json") val contentJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** 长期记忆（v2）。[tags] 逗号分隔。删 bot 时连带删除。 */
@Entity(
    tableName = "memories",
    foreignKeys = [ForeignKey(entity = BotEntity::class, parentColumns = ["id"], childColumns = ["bot_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bot_id")],
)
data class MemoryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "bot_id") val botId: String,
    val content: String,
    val tags: String,
    val pinned: Boolean,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "last_used_at") val lastUsedAt: Long?,
)

/** 技能（v2）。 */
@Entity(tableName = "skills", indices = [Index(value = ["name"], unique = true)])
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    val builtin: Boolean,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * 自动任务（v2）。[triggerJson] 是 [com.konglong.kbot.core.automation.Trigger] 的 JSON。
 * [sessionId] 不设外键：session 被删了任务照样能跑（改成新建 session）。
 */
@Entity(
    tableName = "automations",
    foreignKeys = [ForeignKey(entity = BotEntity::class, parentColumns = ["id"], childColumns = ["bot_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bot_id"), Index("enabled")],
)
data class AutomationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "bot_id") val botId: String,
    val title: String,
    val prompt: String,
    @ColumnInfo(name = "trigger_json") val triggerJson: String,
    @ColumnInfo(name = "session_id") val sessionId: String?,
    @ColumnInfo(name = "display_mode") val displayMode: String,
    val enabled: Boolean,
    @ColumnInfo(name = "last_run_at") val lastRunAt: Long?,
    @ColumnInfo(name = "next_run_at") val nextRunAt: Long?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
