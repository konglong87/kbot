package com.konglong.kbot.data.repo

import androidx.room.withTransaction
import com.konglong.kbot.core.skill.BuiltinSkillProtectedException
import com.konglong.kbot.core.skill.Skill
import com.konglong.kbot.core.skill.SkillNameTakenException
import com.konglong.kbot.core.skill.SkillRepository
import com.konglong.kbot.data.BuiltinSkills
import com.konglong.kbot.data.db.KbotDatabase
import com.konglong.kbot.data.db.SkillEntity
import com.konglong.kbot.data.decodeToolGroups
import com.konglong.kbot.data.encodeToolGroups
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 技能仓库。内置技能在第一次用到仓库时写入（已有就用新内容覆盖，保留创建时间），
 * 所以任何一个方法被调用之前，库里一定有内置技能。名字不区分大小写地唯一。
 */
class RoomSkillRepository(private val db: KbotDatabase) : SkillRepository {
    private val dao = db.skills()
    private val seedLock = Mutex()
    @Volatile private var seeded = false

    override fun observeAll(): Flow<List<Skill>> = flow {
        ensureBuiltins()
        emitAll(dao.observeAll().map { list -> list.map { it.toDomain() } })
    }

    override suspend fun get(id: String): Skill? {
        ensureBuiltins()
        return dao.get(id)?.toDomain()
    }

    override suspend fun getAll(ids: Collection<String>): List<Skill> {
        if (ids.isEmpty()) return emptyList()
        ensureBuiltins()
        return dao.getAll(ids.distinct()).map { it.toDomain() }
    }

    override suspend fun upsert(skill: Skill) {
        ensureBuiltins()
        val name = skill.name.trim()
        require(name.isNotEmpty()) { "技能名字不能为空" }
        db.withTransaction {
            val existing = dao.get(skill.id)
            if (existing?.builtin == true) throw BuiltinSkillProtectedException(existing.name)
            dao.findByName(name)?.takeIf { it.id != skill.id }?.let { throw SkillNameTakenException(name) }
            // 内置身份只由仓库自己授予，外面传进来的一律当作用户技能。
            val entity = skill.copy(name = name, builtin = false).toEntity()
            dao.upsert(if (existing != null) entity.copy(createdAt = existing.createdAt) else entity)
        }
    }

    override suspend fun delete(id: String) {
        ensureBuiltins()
        db.withTransaction {
            val existing = dao.get(id) ?: return@withTransaction
            if (existing.builtin) throw BuiltinSkillProtectedException(existing.name)
            dao.delete(id)
            // 顺手把挂着它的 bot 上的 id 摘掉，免得留下指向空的引用。
            dao.botsMentioning(id).forEach { bot ->
                val ids = decodeToolGroups(bot.skillIds)
                if (id in ids) db.bots().upsert(bot.copy(skillIds = encodeToolGroups(ids - id)))
            }
        }
    }

    private suspend fun ensureBuiltins() {
        if (seeded) return
        seedLock.withLock {
            if (seeded) return
            db.withTransaction {
                BuiltinSkills.all(System.currentTimeMillis()).forEach { builtin ->
                    val current = dao.get(builtin.id)
                    // 同名的用户技能已经占了名字：这条内置技能这次先不写，免得撞唯一索引。
                    if (dao.findByName(builtin.name)?.let { it.id != builtin.id } == true) return@forEach
                    val entity = builtin.toEntity()
                    dao.upsert(if (current != null) entity.copy(createdAt = current.createdAt) else entity)
                }
            }
            seeded = true
        }
    }
}

private fun Skill.toEntity() = SkillEntity(
    id = id,
    name = name,
    description = description,
    instructions = instructions,
    builtin = builtin,
    createdAt = createdAtMillis,
    updatedAt = updatedAtMillis,
)

private fun SkillEntity.toDomain() = Skill(
    id = id,
    name = name,
    description = description,
    instructions = instructions,
    builtin = builtin,
    createdAtMillis = createdAt,
    updatedAtMillis = updatedAt,
)
