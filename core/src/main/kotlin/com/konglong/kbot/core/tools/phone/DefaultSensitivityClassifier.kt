package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Sensitivity
import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.screen.UiNode

/**
 * 按要点的控件文字和要输入的内容，识别付款、转账、发消息、删除、授权、账号操作。
 * 只看点击和输入；滑动、返回、回桌面、打开 App 不算敏感。
 * 宁可多问一句：同一个词在不同界面可能误报，但漏掉付款比多弹一次确认严重得多。
 */
class DefaultSensitivityClassifier : SensitivityClassifier {

    override fun classify(action: ScreenAction, snapshot: ScreenSnapshot?): Sensitivity? = when (action) {
        is ScreenAction.TapNode -> NodeLabels.byId(snapshot, action.nodeId)?.let { classifyTap(it, snapshot) }
        is ScreenAction.Tap -> NodeLabels.hitTarget(snapshot, action.x, action.y)?.let { classifyTap(it, snapshot) }
        is ScreenAction.InputText -> classifyInput(action, snapshot)
        else -> null
    }

    private fun classifyTap(node: UiNode, snapshot: ScreenSnapshot?): Sensitivity? {
        val labels = NodeLabels.labelsOf(snapshot, node)
        for (rule in RULES) {
            val hit = labels.firstOrNull { rule.matches(it) } ?: continue
            return Sensitivity(rule.kind, summarize(rule.kind, hit, snapshot))
        }
        return null
    }

    private fun summarize(kind: SensitiveKind, label: String, snapshot: ScreenSnapshot?): String {
        val where = snapshot?.packageName?.let { "在 $it 里" } ?: ""
        val l = label.take(24)
        return when (kind) {
            SensitiveKind.PAYMENT -> {
                val amount = snapshot?.nodes?.asSequence()
                    ?.flatMap { sequenceOf(it.text, it.contentDescription) }
                    ?.filterNotNull()?.mapNotNull { AMOUNT.find(it)?.value }?.firstOrNull()
                "${where}要点击「$l」，可能产生付款或转账" + (amount?.let { "（屏幕上出现金额 $it）" } ?: "")
            }
            SensitiveKind.SEND_MESSAGE -> {
                val draft = snapshot?.nodes?.firstOrNull { it.editable && !it.text.isNullOrBlank() }?.text?.trim()
                "${where}要点击「$l」，把内容发出去" + (draft?.let { "：${it.take(40)}" } ?: "")
            }
            SensitiveKind.DELETE -> "${where}要点击「$l」，可能无法恢复"
            SensitiveKind.PERMISSION -> "${where}要点击「$l」，授予权限或同意授权"
            SensitiveKind.ACCOUNT -> "${where}要点击「$l」，属于账号相关操作"
            SensitiveKind.OTHER -> "${where}要点击「$l」"
        }
    }

    private fun classifyInput(action: ScreenAction.InputText, snapshot: ScreenSnapshot?): Sensitivity? {
        val where = snapshot?.packageName?.let { "在 $it 里" } ?: ""
        val digits = action.text.filter { it.isDigit() }
        val cardLike = digits.length in 15..19 && action.text.all { it.isDigit() || it == ' ' || it == '-' }
        if (cardLike) return Sensitivity(SensitiveKind.PAYMENT, "${where}要输入一串像银行卡号的数字")

        val target = action.nodeId?.let { NodeLabels.byId(snapshot, it) }
            ?: snapshot?.nodes?.firstOrNull { it.editable && it.focused }
        if (target != null && isSecretField(target)) {
            return Sensitivity(SensitiveKind.ACCOUNT, "${where}要往密码或验证码输入框里填内容")
        }
        return null
    }

    private fun isSecretField(n: UiNode): Boolean {
        if (n.className.lowercase().contains("password")) return true
        val hay = listOfNotNull(n.hint, n.contentDescription, n.resourceId).joinToString(" ").lowercase()
        return SECRET_WORDS.any { it in hay }
    }

    private class Rule(val kind: SensitiveKind, val words: List<String>, val deny: List<String> = emptyList()) {
        fun matches(label: String): Boolean {
            val l = label.trim().lowercase()
            if (l.isEmpty() || l.length > MAX_LABEL) return false
            if (deny.any { it in l }) return false
            return matchers.any { it(l) }
        }

        // 英文词按单词边界匹配，避免 display 之类误报；中文直接子串匹配
        private val matchers: List<(String) -> Boolean> = words.map { w ->
            if (w.all { it.code < 128 }) {
                val re = Regex("\\b" + Regex.escape(w) + "\\b")
                val f: (String) -> Boolean = { re.containsMatchIn(it) }
                f
            } else {
                val f: (String) -> Boolean = { w in it }
                f
            }
        }
    }

    private companion object {
        const val MAX_LABEL = 24
        val AMOUNT = Regex("[¥￥$]\\s?\\d+(?:[.,]\\d+)?")
        val SECRET_WORDS = listOf("密码", "口令", "验证码", "password", "passwd", "pwd", "cvv", "安全码")

        // 顺序就是优先级：付款 > 删除 > 账号 > 授权 > 发送
        val RULES = listOf(
            Rule(
                SensitiveKind.PAYMENT,
                listOf("支付", "付款", "转账", "汇款", "充值", "提现", "购买", "下单", "提交订单", "发红包", "塞钱",
                    "pay", "checkout", "purchase", "buy now", "place order", "send money", "transfer"),
                deny = listOf("支付方式", "支付设置", "支付宝", "payment method", "payment settings"),
            ),
            Rule(
                SensitiveKind.DELETE,
                listOf("删除", "清空", "清除", "卸载", "格式化", "恢复出厂", "销毁",
                    "delete", "erase", "uninstall", "clear all", "clear data", "factory reset", "remove"),
            ),
            Rule(
                SensitiveKind.ACCOUNT,
                listOf("退出登录", "退出账号", "注销", "登出", "修改密码", "重置密码", "解绑", "换绑", "绑定手机", "绑定邮箱",
                    "log out", "logout", "sign out", "change password", "reset password", "unlink"),
            ),
            Rule(
                SensitiveKind.PERMISSION,
                listOf("允许", "授权", "始终允许", "同意并继续", "同意授权", "allow", "grant", "authorize", "accept all"),
                deny = listOf("不允许", "禁止", "拒绝", "don't allow", "do not allow", "deny"),
            ),
            Rule(
                SensitiveKind.SEND_MESSAGE,
                listOf("发送", "发表", "发布", "回复", "转发", "send", "post", "publish", "reply", "forward"),
                deny = listOf("发送验证码", "获取验证码", "发送给我"),
            ),
        )
    }
}
