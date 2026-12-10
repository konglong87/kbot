package com.konglong.kbot.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.konglong.kbot.core.tool.ToolGroups
import com.konglong.kbot.data.BuiltinSkills
import com.konglong.kbot.data.DefaultBots
import com.konglong.kbot.data.encodeToolGroups

/** v1 → v2：bot 加技能列，新增记忆、技能、自动任务三张表。建表语句取自 schemas/2.json，和 Room 期望的结构一字不差。 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        MIGRATION_1_2_SQL.forEach { db.execSQL(it) }
        // 老用户的默认管家也打开记忆、技能和定时任务；用户自己改过工具开关的不动
        db.execSQL(
            "UPDATE `bots` SET `tool_groups` = ?, `skill_ids` = ? WHERE `id` = ? AND `tool_groups` = 'phone'",
            arrayOf<Any>(
                encodeToolGroups(setOf(ToolGroups.PHONE, ToolGroups.MEMORY, ToolGroups.SKILLS, ToolGroups.SCHEDULE)),
                encodeToolGroups(BuiltinSkills.PHONE_BUTLER_SKILL_IDS),
                DefaultBots.PHONE_BUTLER_ID,
            ),
        )
    }
}

internal val MIGRATION_1_2_SQL = listOf(
    "ALTER TABLE `bots` ADD COLUMN `skill_ids` TEXT NOT NULL DEFAULT ''",
    "CREATE TABLE IF NOT EXISTS `memories` (`id` TEXT NOT NULL, `bot_id` TEXT NOT NULL, `content` TEXT NOT NULL, `tags` TEXT NOT NULL, `pinned` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `last_used_at` INTEGER, PRIMARY KEY(`id`), FOREIGN KEY(`bot_id`) REFERENCES `bots`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    "CREATE INDEX IF NOT EXISTS `index_memories_bot_id` ON `memories` (`bot_id`)",
    "CREATE TABLE IF NOT EXISTS `skills` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `instructions` TEXT NOT NULL, `builtin` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
    "CREATE UNIQUE INDEX IF NOT EXISTS `index_skills_name` ON `skills` (`name`)",
    "CREATE TABLE IF NOT EXISTS `automations` (`id` TEXT NOT NULL, `bot_id` TEXT NOT NULL, `title` TEXT NOT NULL, `prompt` TEXT NOT NULL, `trigger_json` TEXT NOT NULL, `session_id` TEXT, `display_mode` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `last_run_at` INTEGER, `next_run_at` INTEGER, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`bot_id`) REFERENCES `bots`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
    "CREATE INDEX IF NOT EXISTS `index_automations_bot_id` ON `automations` (`bot_id`)",
    "CREATE INDEX IF NOT EXISTS `index_automations_enabled` ON `automations` (`enabled`)",
)

val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2)
