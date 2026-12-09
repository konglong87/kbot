package com.konglong.kbot.core.skill

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * 技能：一段可复用的做事方法（Markdown），比如「在外卖 App 里按口味点餐的步骤」。
 * bot 在 [com.konglong.kbot.core.bot.BotConfig.skillIds] 里挂上技能后，系统提示词里会列出名字和简介，
 * 模型需要时用工具把完整的 [instructions] 读进来。
 */
@Serializable
data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val instructions: String,
    /** 应用自带的技能，可以停用但不能删除。 */
    val builtin: Boolean = false,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

/** 由 :data 实现。 */
interface SkillRepository {
    fun observeAll(): Flow<List<Skill>>
    suspend fun get(id: String): Skill?
    suspend fun getAll(ids: Collection<String>): List<Skill>
    suspend fun upsert(skill: Skill)
    suspend fun delete(id: String)
}
