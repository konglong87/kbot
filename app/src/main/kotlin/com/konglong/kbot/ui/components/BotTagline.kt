package com.konglong.kbot.ui.components

import com.konglong.kbot.core.bot.BotConfig

/** 列表里给 bot 的一句话介绍：优先用语气，其次开场白，最后才用人设（人设是写给模型看的，读起来像说明书）。 */
val BotConfig.tagline: String
    get() = tone.ifBlank { greeting }.ifBlank { persona }.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
