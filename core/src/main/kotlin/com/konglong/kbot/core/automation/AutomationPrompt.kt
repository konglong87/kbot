package com.konglong.kbot.core.automation

/** 自动任务为什么被触发，写进发给 bot 的那句话里。 */
sealed interface FireCause {
    data class Time(val scheduledAtMillis: Long) : FireCause
    data class Notification(val appName: String, val snippet: String?) : FireCause
    data class SessionFinished(val sessionTitle: String) : FireCause
}

object AutomationPrompt {
    /**
     * 发给 bot 的用户消息：第一行就是用户当初写下的要做的事，后面一段括号交代这是自动触发的、为什么触发。
     * 括号里不用直角引号，免得和要做的事里的「」混在一起。
     */
    fun build(automation: Automation, cause: FireCause, nowMillis: Long, zone: java.time.ZoneId): String = buildString {
        append("【自动任务】").append(automation.prompt.trim())
        append("\n\n（")
        append(
            when (cause) {
                is FireCause.Time -> "到点了，" + TriggerText.dateTime(cause.scheduledAtMillis, nowMillis, zone)
                is FireCause.Notification -> "刚收到《${cause.appName}》的通知" +
                    (cause.snippet?.takeIf { it.isNotBlank() }?.let { "：$it" } ?: "")
                is FireCause.SessionFinished -> "任务《${cause.sessionTitle}》刚刚跑完了"
            },
        )
        append("。任务名：").append(automation.title)
        append("。这条消息是系统按用户事先的设定自动发出的，用户此刻不一定在手机旁；办完后用一两句话交代结果。）")
    }
}
