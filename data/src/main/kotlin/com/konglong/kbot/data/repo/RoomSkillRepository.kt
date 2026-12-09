package com.konglong.kbot.data.repo

import com.konglong.kbot.core.skill.Skill
import com.konglong.kbot.core.skill.SkillRepository
import com.konglong.kbot.data.db.KbotDatabase
import kotlinx.coroutines.flow.Flow

/** W7 实现。构造函数不要改。 */
class RoomSkillRepository(private val db: KbotDatabase) : SkillRepository {
    override fun observeAll(): Flow<List<Skill>> = TODO("W7 实现")
    override suspend fun get(id: String): Skill? = TODO("W7 实现")
    override suspend fun getAll(ids: Collection<String>): List<Skill> = TODO("W7 实现")
    override suspend fun upsert(skill: Skill): Unit = TODO("W7 实现")
    override suspend fun delete(id: String): Unit = TODO("W7 实现")
}
