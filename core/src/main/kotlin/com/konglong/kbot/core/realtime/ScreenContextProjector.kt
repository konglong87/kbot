package com.konglong.kbot.core.realtime

import com.konglong.kbot.core.screen.ScreenSnapshot
import com.konglong.kbot.core.screen.UiNode
import java.security.MessageDigest

/** Consent is per-call and deliberately cannot be reconstructed from persisted app settings. */
class ScreenShareConsent private constructor() {
    @Volatile private var active = true
    fun revoke() { active = false }
    fun permitsCapture() = active
    companion object { fun grantForCurrentCall() = ScreenShareConsent() }
}

data class ScreenContextFrame(
    val revision: Long,
    val packageName: String,
    val width: Int,
    val height: Int,
    val content: String,
    val digest: String,
)

/** UI-only cloud projection. Never forwards modelText, screenshots or editable field contents. */
class ScreenContextProjector(
    private val maxNodes: Int = DEFAULT_MAX_NODES,
    private val maxChars: Int = DEFAULT_MAX_CHARS,
) {
    init { require(maxNodes > 0 && maxChars > 0) }

    /** Sanitized snapshot for screen tools; action IDs/bounds survive, raw field values do not. */
    fun sanitizeForTools(snapshot: ScreenSnapshot, consent: ScreenShareConsent): ScreenSnapshot? {
        val pkg = snapshot.packageName?.takeIf(String::isNotBlank) ?: return null
        if (!consent.permitsCapture() || snapshot.width <= 0 || snapshot.height <= 0 || sensitivePackage(pkg)) return null
        if (snapshot.nodes.any { node ->
                (node.editable && secretNode(node)) ||
                    listOfNotNull(node.text, node.contentDescription, node.hint, node.resourceId).any(::sensitive)
            }) return null
        val sanitized = snapshot.nodes.map { node ->
            if (node.editable) node.copy(text = null, contentDescription = null, hint = null, resourceId = null)
            else node.copy(
                text = node.text?.let(::redactPatterns),
                contentDescription = node.contentDescription?.let(::redactPatterns),
                hint = node.hint?.takeUnless(::containsPersonalOrSensitiveData)?.let(::redactPatterns),
                resourceId = node.resourceId?.takeUnless(::containsPersonalOrSensitiveData),
            )
        }
        val lines = sanitized.asSequence().mapNotNull { safeLine(it, snapshot.width, snapshot.height) }
            .take(DEFAULT_MAX_NODES).toList()
        return snapshot.copy(nodes = sanitized, modelText = lines.joinToString("\n").take(DEFAULT_MAX_CHARS))
    }

    fun allowsVisualFrame(snapshot: ScreenSnapshot, consent: ScreenShareConsent): Boolean {
        if (!consent.permitsCapture()) return false
        val pkg = snapshot.packageName?.takeIf(String::isNotBlank) ?: return false
        if (sensitivePackage(pkg)) return false
        if (snapshot.nodes.any { it.editable }) return false
        return snapshot.nodes.none { node ->
            listOfNotNull(node.text, node.contentDescription, node.hint, node.resourceId)
                .any(::containsPersonalOrSensitiveData)
        }
    }

    fun project(revision: Long, snapshot: ScreenSnapshot, consent: ScreenShareConsent): ScreenContextFrame? {
        if (!consent.permitsCapture()) return null
        val pkg = snapshot.packageName?.takeIf(String::isNotBlank) ?: return null
        if (snapshot.width <= 0 || snapshot.height <= 0) return null
        if (sensitivePackage(pkg) || snapshot.nodes.any { node ->
                listOfNotNull(node.text, node.contentDescription, node.hint, node.resourceId).any(::sensitive)
            }) return null
        val lines = ArrayList<String>(minOf(snapshot.nodes.size, maxNodes))
        var used = 0
        for (node in snapshot.nodes) {
            if (lines.size == maxNodes || used >= maxChars) break
            val line = safeLine(node, snapshot.width, snapshot.height) ?: continue
            val bounded = line.take(maxChars - used)
            if (bounded.isEmpty()) break
            lines += bounded
            used += bounded.length + 1
        }
        val body = lines.joinToString("\n")
        val canonical = "$pkg|${snapshot.width}x${snapshot.height}|$body"
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return ScreenContextFrame(revision, pkg.take(MAX_PACKAGE_CHARS), snapshot.width, snapshot.height, body, digest)
    }

    private fun safeLine(node: UiNode, width: Int, height: Int): String? {
        val b = node.bounds
        if (b.right <= 0 || b.bottom <= 0 || b.left >= width || b.top >= height) return null
        val editable = node.editable
        val text = if (editable) null else listOfNotNull(node.text, node.contentDescription)
            .firstOrNull { value -> value.isNotBlank() && !sensitive(value) }
            ?.replace(WHITESPACE, " ")?.take(MAX_LABEL_CHARS)?.let(::redactPatterns)
        val placeholder = when {
            editable && secretNode(node) -> "[sensitive input hidden]"
            editable -> "[input value hidden]"
            sensitive(node.hint.orEmpty()) -> "[sensitive content hidden]"
            else -> text
        }
        if (placeholder == null && !node.clickable && !node.scrollable && !node.checkable && !editable) return null
        val role = when {
            editable -> "input"
            node.checkable -> "switch"
            node.scrollable -> "scroll"
            node.clickable -> "button"
            else -> "text"
        }
        val label = placeholder ?: role
        val state = if (node.checkable) if (node.checked) " checked" else " unchecked" else ""
        return "$role#${node.id} $label$state [${b.left},${b.top},${b.right},${b.bottom}]"
    }

    private fun secretNode(node: UiNode) = node.className.contains("password", true) ||
        listOfNotNull(node.hint, node.contentDescription, node.resourceId).any(::sensitive)

    private fun sensitive(value: String) = BLOCKING_WORDS.any { it.containsMatchIn(value) }
    private fun containsPersonalOrSensitiveData(value: String) = sensitive(value) || EMAIL.containsMatchIn(value) ||
        PHONE.containsMatchIn(value) || OTP.containsMatchIn(value) || LONG_NUMBER.containsMatchIn(value) || CHINA_ID.containsMatchIn(value) ||
        value.count(Char::isDigit) in MIN_PERSONAL_DIGITS..MAX_PERSONAL_DIGITS
    private fun redactPatterns(value: String) = value.replace(EMAIL, "[email hidden]")
        .replace(PHONE, "[phone hidden]").replace(CARD_LIKE, "[number hidden]").replace(OTP, "[code hidden]")
    private fun sensitivePackage(value: String) = SENSITIVE_PACKAGE_WORDS.any { it.containsMatchIn(value) } ||
        SENSITIVE_PACKAGES.any { value.equals(it, ignoreCase = true) || value.startsWith("$it.", ignoreCase = true) }

    private companion object {
        const val DEFAULT_MAX_NODES = 120
        const val DEFAULT_MAX_CHARS = 12_000
        const val MAX_LABEL_CHARS = 160
        const val MAX_PACKAGE_CHARS = 180
        val WHITESPACE = Regex("\\s+")
        val SENSITIVE_PACKAGE_WORDS = listOf("bank", "wallet", "pay", "authenticator", "password", "credential")
            .map { Regex("(?i)${Regex.escape(it)}") }
        /** 包名里看不出来的银行、理财、支付和密码管理应用；名单不可能完整，漏掉的靠界面文字兜底。 */
        val SENSITIVE_PACKAGES = listOf(
            // 银行
            "com.icbc", "cmb.pb", "com.cmbchina", "com.chinamworld", "com.bankcomm", "com.cib", "com.cmbc",
            // 数字人民币、券商、理财
            "cn.gov.pbc.dcep", "com.hexin.plat.android", "com.eastmoney.android", "com.antfortune.wealth", "com.jd.jrapp",
            // 海外支付、银行和加密货币
            "com.venmo", "com.squareup.cash", "com.revolut", "com.transferwise", "com.chase", "com.wf", "com.infonow.bofa",
            "com.coinbase", "com.binance", "io.metamask",
            // 密码管理和两步验证
            "com.x8bit.bitwarden", "com.bitwarden", "com.lastpass", "com.dashlane", "com.callpod.android_apps.keeper",
            "keepass2android", "com.kunzisoft.keepass", "com.authy", "proton.android.pass", "me.proton.android.pass",
        )
        val BLOCKING_WORDS = listOf(
            "password", "passwd", "pwd", "验证码", "口令", "密码", "cvv", "安全码", "银行卡", "信用卡",
            "身份证", "社保卡", "支付密码", "转账", "余额", "可用额度", "account balance", "available balance", "payment", "bank account", "card number", "security code",
            "verification code", "one-time code", "social security", "passport",
        ).map { Regex("(?i)${Regex.escape(it)}") }
        val EMAIL = Regex("(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b")
        val PHONE = Regex("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)")
        val OTP = Regex("(?<!\\d)\\d{6}(?!\\d)")
        val LONG_NUMBER = Regex("(?<!\\d)\\d{10,19}(?!\\d)")
        val CHINA_ID = Regex("(?<![0-9A-Za-z])[0-9]{17}[0-9Xx](?![0-9A-Za-z])")
        val CARD_LIKE = Regex("(?<![0-9])(?:[0-9][ -]?){10,18}[0-9](?![0-9])")
        const val MIN_PERSONAL_DIGITS = 10
        const val MAX_PERSONAL_DIGITS = 19
    }
}
