package com.konglong.kbot.core.skill

/** 技能名字已经被另一个技能占用。界面直接把 [message] 显示给用户。 */
class SkillNameTakenException(val skillName: String) : IllegalArgumentException("已经有一个叫「$skillName」的技能了，换个名字吧")

/** 对内置技能做了不允许的事（改内容、删除）。想改请先复制一份。 */
class BuiltinSkillProtectedException(val skillName: String) : IllegalStateException("「$skillName」是内置技能，不能直接修改或删除，可以复制一份再改")
