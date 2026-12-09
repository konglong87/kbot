package com.konglong.kbot.core.automation

import com.konglong.kbot.core.tool.Tool

/** W8 实现：让 bot 帮用户定提醒、定时任务、查看和取消，组名 ToolGroups.SCHEDULE。签名不要改。 */
object ScheduleTools {
    fun create(
        repo: AutomationRepository,
        scheduler: AutomationScheduler,
        clock: () -> Long = System::currentTimeMillis,
    ): List<Tool> = emptyList()
}
