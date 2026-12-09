package com.konglong.kbot.ui.skills

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.konglong.kbot.core.skill.Skill
import com.konglong.kbot.core.skill.SkillNameTakenException
import com.konglong.kbot.core.skill.SkillRepository
import kotlinx.coroutines.flow.first
import java.util.UUID

/** 保存的结果：成功，或一句能直接给用户看的失败原因。 */
sealed interface SaveOutcome {
    data class Saved(val id: String) : SaveOutcome
    data class NameTaken(val message: String) : SaveOutcome
    data object NameBlank : SaveOutcome
    data object BodyBlank : SaveOutcome
}

/**
 * 技能编辑页的状态：加载、改草稿、保存、复制、删除。
 * 内置技能只读（[readOnly]），想改要先 [duplicate] 出一份自己的。
 */
class SkillEditorState(
    private val repo: SkillRepository,
    private val skillId: String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    var loaded by mutableStateOf(skillId == null)
        private set
    var notFound by mutableStateOf(false)
        private set
    var name by mutableStateOf("")
        private set
    var description by mutableStateOf("")
        private set
    var instructions by mutableStateOf("")
        private set
    var readOnly by mutableStateOf(false)
        private set
    private var original: Skill? = null

    val isNew: Boolean get() = skillId == null
    val dirty: Boolean
        get() {
            val o = original
            return if (o == null) name.isNotBlank() || description.isNotBlank() || instructions.isNotBlank()
            else name != o.name || description != o.description || instructions != o.instructions
        }

    suspend fun load() {
        if (skillId == null) return
        val skill = repo.get(skillId)
        if (skill == null) {
            notFound = true
        } else {
            original = skill
            name = skill.name
            description = skill.description
            instructions = skill.instructions
            readOnly = skill.builtin
        }
        loaded = true
    }

    fun changeName(value: String) { if (!readOnly) name = value }
    fun changeDescription(value: String) { if (!readOnly) description = value }
    fun changeInstructions(value: String) { if (!readOnly) instructions = value }

    suspend fun save(): SaveOutcome {
        if (readOnly) return SaveOutcome.Saved(skillId.orEmpty())
        if (name.isBlank()) return SaveOutcome.NameBlank
        if (instructions.isBlank()) return SaveOutcome.BodyBlank
        val now = clock()
        val base = original
        val skill = Skill(
            id = base?.id ?: newId(),
            name = name.trim(),
            description = description.trim(),
            instructions = instructions.trim(),
            builtin = false,
            createdAtMillis = base?.createdAtMillis ?: now,
            updatedAtMillis = now,
        )
        return try {
            repo.upsert(skill)
            original = skill
            SaveOutcome.Saved(skill.id)
        } catch (e: SkillNameTakenException) {
            SaveOutcome.NameTaken(e.message.orEmpty())
        }
    }

    /** 复制当前技能为一份自己的（名字自动加「（副本）」，不和现有的重名），返回新技能的 id。 */
    suspend fun duplicate(): String? {
        val source = original ?: return null
        val taken = runCatching { repo.observeAll().first().map { it.name } }.getOrDefault(emptyList())
        val now = clock()
        val copy = source.copy(
            id = newId(),
            name = copyName(source.name, taken),
            builtin = false,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        repo.upsert(copy)
        return copy.id
    }

    suspend fun delete() {
        val o = original ?: return
        if (!o.builtin) repo.delete(o.id)
    }

    companion object {
        /** 「X（副本）」「X（副本 2）」……取第一个没被占用的。 */
        fun copyName(base: String, taken: Collection<String>): String {
            val used = taken.map { it.lowercase() }.toSet()
            val first = "$base（副本）"
            if (first.lowercase() !in used) return first
            var n = 2
            while ("$base（副本 $n）".lowercase() in used) n++
            return "$base（副本 $n）"
        }
    }
}
