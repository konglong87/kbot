package com.konglong.kbot.core.tools.phone

import com.konglong.kbot.core.confirm.SensitiveKind
import com.konglong.kbot.core.screen.ScreenAction
import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.Sensitivity
import com.konglong.kbot.core.screen.SensitivityClassifier
import com.konglong.kbot.core.screen.UiNode

/**
 * 按要点的控件文字、要输入的内容和同屏的其他内容，识别付款、转账、发消息、删除、授权、账号操作。
 * 点击、长按、滑动（按起点）、输入都要看；返回、回桌面、打开 App 不算敏感。
 * 「确定 / 提交」这类通用按钮本身不算敏感，但同屏有付款、删除等线索时算；
 * 点在没有文字的位置（网页、游戏引擎画的按钮）时，同屏有敏感线索也要问。
 * 宁可多问一句：同一个词在不同界面可能误报，但漏掉付款比多弹一次确认严重得多。
 */
class DefaultSensitivityClassifier : SensitivityClassifier {

    override fun classify(action: ScreenAction, snapshot: ScreenSnapshot?): Sensitivity? = when (action) {
        is ScreenAction.TapNode -> NodeLabels.byId(snapshot, action.nodeId)?.let { classifyTap(it, snapshot) }
        is ScreenAction.Tap -> classifyPoint(action.x, action.y, snapshot)
        is ScreenAction.LongPress -> classifyPoint(action.x, action.y, snapshot)
        // 「滑动付款」「右滑发送」这类控件看起点
        is ScreenAction.Swipe -> classifyPoint(action.fromX, action.fromY, snapshot)
        is ScreenAction.InputText -> classifyInput(action, snapshot)
        else -> null
    }

    private fun classifyPoint(x: Int, y: Int, snapshot: ScreenSnapshot?): Sensitivity? {
        // 点在任何控件之外（比如屏幕外）不会触发什么，不用问
        val node = NodeLabels.hitTarget(snapshot, x, y) ?: return null
        val labels = NodeLabels.labelsOf(snapshot, node).filter { it.isNotBlank() }
        if (labels.isNotEmpty()) return classifyTap(node, snapshot)
        // 有控件但没有文字说明（网页、自绘界面）：只能靠同屏线索判断
        val cue = screenCue(snapshot, exclude = null) ?: return null
        val where = snapshot?.packageName?.let { "在 $it 里" } ?: ""
        return Sensitivity(cue.first, "${where}要点一个没有文字说明的位置，屏幕上有「${cue.second.take(24)}」等内容")
    }

    private fun classifyTap(node: UiNode, snapshot: ScreenSnapshot?): Sensitivity? {
        val labels = NodeLabels.labelsOf(snapshot, node)
        for (rule in RULES) {
            val hit = labels.firstOrNull { rule.matches(it) } ?: continue
            return Sensitivity(rule.kind, summarize(rule.kind, hit, snapshot))
        }
        // 通用的「确定 / 提交」：同屏有敏感线索时，按线索的类型问
        val confirm = labels.firstOrNull { CONFIRM.matches(it) } ?: return null
        val cue = screenCue(snapshot, exclude = node) ?: return null
        return Sensitivity(cue.first, summarize(cue.first, confirm, snapshot))
    }

    /** 同屏（除了 [exclude] 本身）有没有付款、删除、账号、授权、发送的线索；有就返回类型和命中的文字。 */
    private fun screenCue(snapshot: ScreenSnapshot?, exclude: UiNode?): Pair<SensitiveKind, String>? {
        val texts = snapshot?.nodes.orEmpty().asSequence()
            .filter { it.id != exclude?.id }
            .flatMap { sequenceOf(it.text, it.contentDescription) }
            .filterNotNull().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        texts.firstOrNull { AMOUNT.containsMatchIn(it) }?.let { return SensitiveKind.PAYMENT to it }
        for (rule in RULES) {
            val hit = texts.firstOrNull { rule.matches(it, maxLength = Int.MAX_VALUE) } ?: continue
            return rule.kind to hit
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

    /**
     * [highImpact] 的规则（付款、删除、账号）对长文字也照样匹配：按钮文字可以被故意写得很长来躲过检查。
     * 其余规则（发送、授权）的词在正文里太常见，长文字只在指定 [maxLength] 时才看。
     */
    private class Rule(
        val kind: SensitiveKind,
        val words: List<String>,
        val deny: List<String> = emptyList(),
        val highImpact: Boolean = false,
    ) {
        fun matches(label: String, maxLength: Int = MAX_LABEL): Boolean {
            val l = label.trim().lowercase()
            if (l.isEmpty()) return false
            if (l.length > maxLength && !highImpact) return false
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

        /** 通用的确认类按钮，本身不敏感，要结合同屏线索。 */
        val CONFIRM = Rule(
            SensitiveKind.OTHER,
            listOf("确定", "确认", "提交", "完成", "继续", "好的", "是的", "ok", "confirm", "submit", "continue", "yes", "done"),
            deny = listOf("取消", "cancel"),
        )
        val AMOUNT = Regex("[¥￥$]\\s?\\d+(?:[.,]\\d+)?")
        val SECRET_WORDS = listOf("密码", "口令", "验证码", "password", "passwd", "pwd", "cvv", "安全码")

        // 顺序就是优先级：付款 > 删除 > 账号 > 授权 > 发送
        val RULES = listOf(
            Rule(
                SensitiveKind.PAYMENT,
                listOf("支付", "付款", "完成支付", "确认支付", "确认付款", "转账", "汇款", "充值", "提现", "购买", "下单", "提交订单", "发红包", "塞钱",
                    "pay", "checkout", "purchase", "buy now", "place order", "send money", "transfer"),
                deny = listOf("支付方式", "支付设置", "payment method", "payment settings"),
                highImpact = true,
            ),
            Rule(
                SensitiveKind.DELETE,
                listOf("删除", "清空", "清除", "卸载", "格式化", "恢复出厂", "销毁",
                    "delete", "erase", "uninstall", "clear all", "clear data", "factory reset", "remove"),
                highImpact = true,
            ),
            Rule(
                SensitiveKind.ACCOUNT,
                listOf("退出登录", "退出账号", "注销", "登出", "修改密码", "重置密码", "解绑", "换绑", "绑定手机", "绑定邮箱",
                    "log out", "logout", "sign out", "change password", "reset password", "unlink"),
                highImpact = true,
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
