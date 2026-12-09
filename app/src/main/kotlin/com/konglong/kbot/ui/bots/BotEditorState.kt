package com.konglong.kbot.ui.bots

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.konglong.kbot.core.bot.Avatar
import com.konglong.kbot.core.bot.BotConfig
import com.konglong.kbot.core.repo.BotRepository
import java.util.UUID
import kotlin.random.Random

/**
 * 角色卡编辑页的状态：加载、改草稿、保存、删除，以及头像图片文件的收尾。
 * 编辑的是草稿，没点保存就不会写库；离开页面时没保存的新图片会被清掉。
 */
class BotEditorState(
    private val bots: BotRepository,
    private val botId: String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val deleteFile: (String) -> Unit = AvatarFiles::delete,
) {
    private val newBotDraft = BotDraft(
        avatar = Avatar.Emoji(AvatarPresets.emojis.random(), AvatarPresets.colors.random()),
    )

    /** 新建 bot 没有要加载的东西，一开始就是 loaded。 */
    var loaded by mutableStateOf(botId == null)
        private set
    var notFound by mutableStateOf(false)
        private set
    var draft by mutableStateOf(newBotDraft)
        private set
    private var baseline by mutableStateOf(newBotDraft)
    private var original: BotConfig? = null

    /** 这次编辑里导入过的图片文件，离开时除了最终保存的那张都要删掉。 */
    private val importedFiles = mutableSetOf<String>()
    private var savedAvatarPath: String? = null

    /** 点「随机灵感」前的草稿，给「撤销」用。 */
    private var beforeIdea: BotDraft? = null

    val isNew: Boolean get() = botId == null
    val dirty: Boolean get() = draft != baseline

    suspend fun load() {
        if (botId == null) return
        val bot = bots.get(botId)
        if (bot == null) {
            notFound = true
        } else {
            original = bot
            draft = bot.toDraft()
            baseline = draft
            savedAvatarPath = (bot.avatar as? Avatar.Image)?.localPath
        }
        loaded = true
    }

    fun update(change: (BotDraft) -> BotDraft) {
        draft = change(draft)
    }

    /** 导入了新的头像图片。如果上一张是本次编辑里导入、还没保存的，直接删掉。 */
    fun setImageAvatar(path: String) {
        importedFiles += path
        dropUnsavedImage(draft.avatar)
        draft = draft.copy(avatar = Avatar.Image(path))
    }

    fun useEmojiAvatar() {
        dropUnsavedImage(draft.avatar)
        draft = draft.copy(avatar = Avatar.Emoji(AvatarPresets.emojis.first(), AvatarPresets.colors.first()))
    }

    private fun dropUnsavedImage(avatar: Avatar) {
        val path = (avatar as? Avatar.Image)?.localPath ?: return
        if (path in importedFiles && path != savedAvatarPath) {
            importedFiles -= path
            deleteFile(path)
        }
    }

    fun applyIdea(idea: PersonaIdea) {
        beforeIdea = draft
        dropUnsavedImage(draft.avatar)
        draft = draft.copy(name = idea.name, avatar = idea.avatar, persona = idea.persona, tone = idea.tone, greeting = idea.greeting)
    }

    fun undoIdea() {
        val previous = beforeIdea ?: return
        beforeIdea = null
        draft = previous
    }

    /** 保存草稿并返回落库的 bot。名字为空时不保存，返回 null。 */
    suspend fun save(): BotConfig? {
        if (!draft.canSave) return null
        val now = clock()
        val bot = draft.toConfig(id = botId ?: UUID.randomUUID().toString(), createdAtMillis = original?.createdAtMillis ?: now, nowMillis = now)
        bots.upsert(bot)

        val oldPath = (original?.avatar as? Avatar.Image)?.localPath
        val newPath = (bot.avatar as? Avatar.Image)?.localPath
        if (oldPath != null && oldPath != newPath) deleteFile(oldPath)
        savedAvatarPath = newPath
        original = bot
        baseline = draft
        return bot
    }

    suspend fun delete() {
        if (botId == null) return
        bots.delete(botId)
        (original?.avatar as? Avatar.Image)?.localPath?.let(deleteFile)
        savedAvatarPath = null
        original = null
    }

    /** 离开页面时调用：清掉导入了却没保存的图片。 */
    fun cleanUp() {
        importedFiles.filter { it != savedAvatarPath }.forEach(deleteFile)
        importedFiles.clear()
    }

    companion object {
        fun randomIdea(random: Random = Random.Default) = PersonaIdeas.random(random)
    }
}
