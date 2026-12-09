package com.konglong.kbot.ui.bots

import com.konglong.kbot.core.bot.Avatar
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PersonaIdeasTest {
    @Test
    fun `同一个种子生成同样的结果`() {
        assertEquals(PersonaIdeas.random(Random(7)), PersonaIdeas.random(Random(7)))
    }

    @Test
    fun `每次生成的内容都完整，人设里带着名字`() {
        repeat(200) { seed ->
            val idea = PersonaIdeas.random(Random(seed))
            assertTrue(idea.name.isNotBlank() && idea.emoji.isNotBlank() && idea.tone.isNotBlank() && idea.greeting.isNotBlank())
            assertTrue(idea.persona.contains(idea.name), "人设应提到名字: ${idea.persona}")
            assertEquals(0xFF, (idea.colorArgb shr 24) and 0xFF, "底色要不透明")
        }
    }

    @Test
    fun `不同种子能产生足够多样的组合`() {
        val personas = (0 until 100).map { PersonaIdeas.random(Random(it)).persona }.toSet()
        assertTrue(personas.size > 60, "只有 ${personas.size} 种")
    }

    @Test
    fun `灵感的头像是 emoji 头像`() {
        val idea = PersonaIdeas.random(Random(1))
        assertEquals(Avatar.Emoji(idea.emoji, idea.colorArgb), idea.avatar)
    }
}
