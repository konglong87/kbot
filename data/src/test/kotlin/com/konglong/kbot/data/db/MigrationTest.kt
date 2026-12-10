package com.konglong.kbot.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), KbotDatabase::class.java)

    @Test
    fun `v1 升到 v2 不丢 bot、session、消息，新列有默认值`() {
        helper.createDatabase(DB, 1).apply {
            execSQL("INSERT INTO bots (id, name, avatar_json, persona, tone, greeting, provider, model, tool_groups, created_at, updated_at) VALUES ('b1', '小满', '{}', 'p', 't', 'g', 'FAKE', NULL, 'phone', 1, 1)")
            execSQL("INSERT INTO sessions (id, bot_id, title, state, display_mode, pinned, archived, last_preview, last_error, created_at, updated_at) VALUES ('s1', 'b1', '标题', 'COMPLETED', 'MAIN', 0, 0, '', NULL, 1, 1)")
            execSQL("INSERT INTO messages (session_id, seq, role, content_json, created_at) VALUES ('s1', 1, 'USER', '[]', 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 2, true, MIGRATION_1_2)
        db.query("SELECT name, skill_ids FROM bots").use { c ->
            c.moveToFirst()
            assertEquals("小满", c.getString(0))
            assertEquals("", c.getString(1))
        }
        db.query("SELECT COUNT(*) FROM messages").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        // 新表能写
        db.execSQL("INSERT INTO memories (id, bot_id, content, tags, pinned, created_at, updated_at, last_used_at) VALUES ('m1', 'b1', '用户住杭州', '', 0, 1, 1, NULL)")
        db.execSQL("INSERT INTO skills (id, name, description, instructions, builtin, created_at, updated_at) VALUES ('k1', '点外卖', 'd', 'i', 0, 1, 1)")
        db.execSQL("INSERT INTO automations (id, bot_id, title, prompt, trigger_json, session_id, display_mode, enabled, last_run_at, next_run_at, created_at, updated_at) VALUES ('a1', 'b1', 't', 'p', '{}', NULL, 'VIRTUAL', 1, NULL, NULL, 1, 1)")
    }

    @Test
    fun `老用户的默认管家升级后打开记忆、技能和定时任务，改过开关的不动`() {
        helper.createDatabase(DB, 1).apply {
            execSQL("INSERT INTO bots (id, name, avatar_json, persona, tone, greeting, provider, model, tool_groups, created_at, updated_at) VALUES ('default-phone-butler', '小满', '{}', 'p', 't', 'g', 'ANTHROPIC', NULL, 'phone', 1, 1)")
            execSQL("INSERT INTO bots (id, name, avatar_json, persona, tone, greeting, provider, model, tool_groups, created_at, updated_at) VALUES ('mine', '我的', '{}', 'p', 't', 'g', 'ANTHROPIC', NULL, 'phone', 1, 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 2, true, MIGRATION_1_2)
        db.query("SELECT tool_groups, skill_ids FROM bots WHERE id = 'default-phone-butler'").use { c ->
            c.moveToFirst()
            assertEquals("memory,phone,schedule,skills", c.getString(0))
            assertEquals("builtin-battery-check,builtin-free-storage,builtin-steady-steps", c.getString(1))
        }
        db.query("SELECT tool_groups FROM bots WHERE id = 'mine'").use { c -> c.moveToFirst(); assertEquals("phone", c.getString(0)) }
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}
