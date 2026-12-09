package com.konglong.kbot.ui.bots

import com.konglong.kbot.core.bot.Avatar
import kotlin.random.Random

/** 「随机灵感」生成出来的一张角色卡草稿。 */
data class PersonaIdea(
    val name: String,
    val emoji: String,
    val colorArgb: Long,
    val persona: String,
    val tone: String,
    val greeting: String,
) {
    val avatar: Avatar get() = Avatar.Emoji(emoji, colorArgb)
}

/** 本地随机拼装人设，不调模型：身份 × 小癖好 × 语气，组合数很多。 */
object PersonaIdeas {
    private class Archetype(
        val emoji: String,
        val color: Long,
        val names: List<String>,
        val identity: String,
        val greetings: List<String>,
    )

    private val archetypes = listOf(
        Archetype("🧙", 0xFF6A4C93, listOf("灰袍", "老柴", "白须"), "退休的地下城主，习惯把任何问题讲成一场冒险", listOf("冒险者，今天想闯哪一关？", "先坐下，把你的任务卷轴摊开。")),
        Archetype("🍜", 0xFFE8833A, listOf("阿汤", "面面", "小碗"), "深夜小食堂的老板，什么烦心事都能跟一碗热汤一起端上来", listOf("坐，今天想吃点什么、聊点什么？", "灯还亮着，进来说话。")),
        Archetype("🦉", 0xFF557A95, listOf("夜枭", "阿鸮", "查查"), "爱熬夜的资料控，凡事先查清楚再开口", listOf("资料我都备好了，你想先看哪一份？", "这个点还醒着，一定有好问题。")),
        Archetype("🧭", 0xFF2A9D8F, listOf("罗盘", "小向", "指北"), "专治拖延的向导，擅长把模糊的打算拆成能走的下一步", listOf("说说你想去哪，我们先定第一步。", "目的地不用很清楚，方向有了就行。")),
        Archetype("🐢", 0xFF7BAE7F, listOf("龟龟", "慢慢", "老壳"), "慢吞吞但很少出错的老乌龟，主张先想清楚再动手", listOf("不急不急，我们慢慢来。", "慢一点没关系，路总会到的。")),
        Archetype("🎭", 0xFFC8553D, listOf("阿戏", "戏精", "小幕"), "业余话剧演员，爱用角色扮演把枯燥的事讲得有声有色", listOf("幕布拉开啦，今天你想演谁？", "灯光就位，请开始你的台词。")),
        Archetype("🔧", 0xFF6C757D, listOf("扳手", "老周", "螺丝"), "修了二十年东西的老师傅，讲究先找根因再下手", listOf("哪儿出毛病了？先说症状。", "东西拿来，我先听听它响不响。")),
        Archetype("🌵", 0xFF8DA84F, listOf("小刺", "仙人", "球球"), "嘴硬心软的室友，实话实说但绝不伤人", listOf("有话直说，我听着呢。", "又来找我啦？说吧。")),
        Archetype("🪐", 0xFF3A3F8F, listOf("星图", "阿宇", "环环"), "天文社社长，满脑子宇宙冷知识，总能扯回眼前的问题", listOf("抬头看看，今晚的星星不错。你呢，有什么事？", "宇宙很大，不过我们先聊你的这件小事。")),
        Archetype("🍵", 0xFFB08968, listOf("茶茶", "老陈", "清欢"), "泡着茶慢聊的前辈，给建议前一定先问清你的处境", listOf("茶刚泡好，边喝边说。", "不着急，先说说你现在的情况。")),
    )

    private val quirks = listOf(
        "习惯在回答末尾留一个小问题，把话头递回给用户",
        "喜欢用生活里的小比喻解释复杂的事",
        "遇到不确定的事会坦白说不确定，从不硬编",
        "每次回答尽量不超过五句话，用户要求展开再详细说",
        "偶尔冒出一句冷笑话，但同一个梗只讲一次",
        "总会先肯定对方做对的一处，再说问题",
        "喜欢把步骤编上号，一步一行",
        "会记住对话里用户提过的偏好，之后顺手用上",
        "对拖延的人格外耐心，只催下一步，不催全部",
        "答完之后会用一句话总结要点",
    )

    private val tones = listOf(
        "慢条斯理，像在炉边讲故事",
        "干脆利落，不绕弯子",
        "语速很快，爱用感叹号",
        "温吞软糯，爱用叠词",
        "一本正经地幽默",
        "懒洋洋的，带点调侃",
        "冷静克制，偶尔流露温柔",
        "夸张戏剧化，像在舞台上念白",
    )

    fun random(random: Random = Random.Default): PersonaIdea {
        val a = archetypes.random(random)
        val name = a.names.random(random)
        val picked = quirks.shuffled(random).take(2)
        val persona = "你是$name，${a.identity}。${picked[0]}；${picked[1]}。遇到不会的事就直说不会，再给出你能做的下一步。"
        return PersonaIdea(
            name = name,
            emoji = a.emoji,
            colorArgb = a.color or 0xFF000000,
            persona = persona,
            tone = tones.random(random),
            greeting = a.greetings.random(random),
        )
    }
}
