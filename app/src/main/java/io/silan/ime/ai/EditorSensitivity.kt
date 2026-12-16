package io.silan.ime.ai

import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.util.Locale

/** Pure Kotlin snapshot of [EditorInfo] fields so sensitivity rules can be unit-tested on JVM. */
data class EditorSignal(
    val inputType: Int = 0,
    val imeOptions: Int = 0,
    val packageName: String? = null,
    val hintText: CharSequence? = null,
    val label: CharSequence? = null,
) {
    companion object {
        fun from(info: EditorInfo): EditorSignal = EditorSignal(
            inputType = info.inputType,
            imeOptions = info.imeOptions,
            packageName = info.packageName,
            hintText = info.hintText,
            label = info.label,
        )
    }
}

/**
 * Privacy circuit-breaker and local-only app scene classifier.
 *
 * Raw package names stay strictly on-device in M3 and are mapped to coarse [AppScene] labels
 * before any prompt is constructed.
 */
object EditorSensitivity {
    // Context hard caps (Section 3.1 & Voice M4 Section 6.2)
    const val MAX_SELECTED_TEXT_CHARS = 1000
    const val REWRITE_BEFORE_MAX_CHARS = 100
    const val REWRITE_AFTER_MAX_CHARS = 100
    const val COMPLETE_BEFORE_MAX_CHARS = 200
    const val ASK_BEFORE_MAX_CHARS = 400
    const val ASK_AFTER_MAX_CHARS = 100
    const val ASK_CLIPBOARD_MAX_CHARS = 400
    const val MAX_CLIPBOARD_AI_CHARS = 2000
    const val VOICE_POLISH_MAX_TRANSCRIPT_CHARS = 2000

    /** EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING (API 26+, safe int bitmask on all SDKs). */
    const val FLAG_NO_PERSONALIZED_LEARNING = 0x01000000

    private val SENSITIVE_PACKAGES: Set<String> = setOf(
        // Password managers
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "com.x8bit.bitwarden",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "com.kunzisoft.keepass.pro",
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet",
        "com.dashlane",
        "com.lastpass.lpandroid",
        "io.enpass.app",
        "proton.android.pass",
        "com.nordpass.android.app.password.manager",
        // Authenticators / 2FA tokens
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.beemdevelopment.aegis",
        "org.fedorahosted.freeotp",
        "org.liberty.android.freeotpplus",
        "com.duo.security.duomobile",
        "com.tencent.token",
        "com.yubico.yubioath",
    )

    /**
     * Built-in finance, payment, banking, brokerage, and crypto-wallet packages that are
     * unconditionally hard-blocked from typing data capture.
     */
    val DEFAULT_FINANCE_PAYMENT_PACKAGES: Set<String> = setOf(
        // Payment & wallets
        "com.eg.android.alipaygphone",
        "com.unionpay",
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash",
        "com.google.android.apps.walletnfcrel",
        "com.samsung.android.spay",
        "com.huawei.wallet",
        "com.mipay.wallet",
        "com.finshell.wallet",
        "com.vivo.wallet",
        // Major Chinese banks
        "com.icbc",
        "com.chinamworld.main",
        "com.chinamworld.bocmbci",
        "com.android.bankabc",
        "com.bankcomm.bankcomm",
        "cmb.pb",
        "com.cmbchina.ccd.pluto.cmbactivity",
        "com.pingan.paces.ccms",
        "com.spdbccc.app",
        "com.cib.cibmb",
        "com.ecitic.bank.mobile",
        "com.cebbank.mobile.cemb",
        "cn.com.cmbc.newmbank",
        "com.yitong.mbank.psbc",
        "com.mybank.android.phone",
        "com.webank.wemoney",
        "com.hxb.mobile.client",
        "com.cgbchina.xpt",
        // Brokers & crypto wallets
        "com.eastmoney.android.berlin",
        "com.hexin.plat.android",
        "com.lphtsccft",
        "com.futunn.android",
        "com.tigerbrokers.stock",
        "io.metamask",
        "com.wallet.crypto.trustapp",
        "com.coinbase.android",
    )

    private val SENSITIVE_ZH_KEYWORDS: List<String> = listOf(
        "密码",
        "口令",
        "验证码",
        "动态码",
        "校验码",
        "身份证",
        "银行卡",
        "卡号",
        "安全码",
        "助记词",
        "私钥",
    )

    private val SENSITIVE_EN_PHRASES: List<String> = listOf(
        "password",
        "passcode",
        "passphrase",
        "verification code",
        "security code",
        "card number",
        "credit card",
        "private key",
        "seed phrase",
        "recovery phrase",
    )

    // ASCII boundary guards prevent false positives such as "opinion", "typing", or "photo".
    private val SENSITIVE_SHORT_TOKEN_REGEX =
        Regex("(?i)(?<![a-z0-9])(pin|otp|cvv|cvc|ssn|2fa|totp)(?![a-z0-9])")

    private val CHAT_PACKAGES: Set<String> = setOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.thunderdog.challegram",
        "com.slack",
        "com.ss.android.lark",
        "com.larksuite.suite",
        "com.alibaba.android.rimet",
        "com.tencent.wework",
        "com.whatsapp",
        "com.discord",
        "org.thoughtcrime.securesms",
        "jp.naver.line.android",
        "com.google.android.apps.messaging",
        "com.android.mms",
    )

    private val EMAIL_PACKAGES: Set<String> = setOf(
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "com.tencent.androidqqmail",
        "com.netease.mail",
        "com.readdle.spark",
        "com.fsck.k9",
        "net.thunderbird.android",
        "ch.protonmail.android",
    )

    private val NOTE_PACKAGES: Set<String> = setOf(
        "notion.id",
        "md.obsidian",
        "com.evernote",
        "com.yinxiang",
        "com.google.android.keep",
        "com.flomoapp.flomo",
        "com.miui.notes",
        "com.samsung.android.app.notes",
        "com.huawei.notepad",
        "com.coloros.note",
        "com.vivo.notes",
        "net.cozic.joplin",
        "com.logseq.app",
    )

    private val CODE_PACKAGES: Set<String> = setOf(
        "com.termux",
        "com.github.android",
        "com.foxdebug.acode",
        "com.foxdebug.acodefree",
        "com.aor.droidedit",
        "io.silan.app",
    )

    private val BROWSER_PACKAGES: Set<String> = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "com.microsoft.emmx",
        "org.mozilla.firefox",
        "org.mozilla.fenix",
        "mark.via.gp",
        "mark.via",
        "com.quark.browser",
        "com.brave.browser",
        "com.opera.browser",
        "com.sec.android.app.sbrowser",
        "com.duckduckgo.mobile.android",
    )

    /** Hard block for ALL AI features (rewrite, completion, Ask Silan). Fails closed on null. */
    fun isAiBlocked(info: EditorInfo?): Boolean {
        if (info == null) return true
        return isAiBlocked(EditorSignal.from(info))
    }

    fun isAiAllowedForEditor(info: EditorInfo?): Boolean = !isAiBlocked(info)

    fun isAiBlocked(
        signal: EditorSignal,
        extraBlockedPackages: Set<String> = emptySet(),
    ): Boolean {
        if (isVoiceBlocked(signal, extraBlockedPackages)) return true
        if (isIncognito(signal)) return true
        return false
    }

    /** True when the host editor requested incognito / no-personalized-learning mode. */
    fun isIncognito(info: EditorInfo?): Boolean =
        info != null && isIncognito(EditorSignal.from(info))

    fun isIncognito(signal: EditorSignal): Boolean =
        (signal.imeOptions and FLAG_NO_PERSONALIZED_LEARNING) != 0

    /**
     * Hard block for ALL voice input (local ASR + mic button hidden).
     * Fails closed on null, password fields, password managers/authenticators, and sensitive hints/labels.
     * Incognito editors remain allowed for on-device offline ASR only (see [isVoicePolishAllowed]).
     */
    fun isVoiceBlocked(info: EditorInfo?): Boolean {
        if (info == null) return true
        return isVoiceBlocked(EditorSignal.from(info))
    }

    fun isVoiceAllowedForEditor(info: EditorInfo?): Boolean = !isVoiceBlocked(info)

    fun isVoiceBlocked(
        signal: EditorSignal,
        extraBlockedPackages: Set<String> = emptySet(),
    ): Boolean {
        if (isPasswordInputType(signal.inputType)) return true
        if (isSensitivePackage(signal.packageName, extraBlockedPackages)) return true
        if (hasSensitiveHintOrLabel(signal.hintText) || hasSensitiveHintOrLabel(signal.label)) return true
        return false
    }

    /**
     * Gate for cloud AI voice polish after on-device ASR finishes.
     * Excludes everything in [isVoiceBlocked] AND incognito editors (`IME_FLAG_NO_PERSONALIZED_LEARNING`).
     */
    fun isVoicePolishAllowed(info: EditorInfo?): Boolean {
        if (info == null) return false
        return isVoicePolishAllowed(EditorSignal.from(info))
    }

    fun isVoicePolishAllowed(
        signal: EditorSignal,
        extraBlockedPackages: Set<String> = emptySet(),
    ): Boolean = !isVoiceBlocked(signal, extraBlockedPackages) && !isIncognito(signal)

    /** Stricter guard for automatic sentence completion (Task 3). */
    fun isCompletionBlocked(info: EditorInfo?): Boolean {
        if (info == null) return true
        return isCompletionBlocked(EditorSignal.from(info))
    }

    fun isCompletionAllowedForEditor(info: EditorInfo?): Boolean = !isCompletionBlocked(info)

    fun isCompletionBlocked(
        signal: EditorSignal,
        extraBlockedPackages: Set<String> = emptySet(),
    ): Boolean {
        if (isAiBlocked(signal, extraBlockedPackages)) return true

        val inputClass = signal.inputType and InputType.TYPE_MASK_CLASS
        val variation = signal.inputType and InputType.TYPE_MASK_VARIATION

        if (inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        ) {
            return true
        }

        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_FILTER
            ) {
                return true
            }
            if ((signal.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) {
                return true
            }
        }

        val imeAction = signal.imeOptions and EditorInfo.IME_MASK_ACTION
        if (imeAction == EditorInfo.IME_ACTION_SEARCH) return true

        return false
    }

    /**
     * Hard circuit breaker for ALL typing-data capture (Tier A & Tier B).
     * Fails closed on null, passwords, incognito, sensitive hints/labels, password managers,
     * authenticators, finance/payment apps, user-excluded packages, numeric/phone/datetime fields,
     * and email/URI/filter/search boxes.
     */
    fun isTypingCaptureBlocked(
        info: EditorInfo?,
        userExcludedPackages: Set<String> = emptySet(),
    ): Boolean {
        if (info == null) return true
        return isTypingCaptureBlocked(EditorSignal.from(info), userExcludedPackages)
    }

    fun isTypingCaptureBlocked(
        signal: EditorSignal,
        userExcludedPackages: Set<String> = emptySet(),
    ): Boolean {
        if (isAiBlocked(signal, userExcludedPackages)) return true
        if (isFinanceOrPaymentPackage(signal.packageName)) return true

        val inputClass = signal.inputType and InputType.TYPE_MASK_CLASS
        val variation = signal.inputType and InputType.TYPE_MASK_VARIATION

        if (inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        ) {
            return true
        }

        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_FILTER
            ) {
                return true
            }
        }

        val imeAction = signal.imeOptions and EditorInfo.IME_MASK_ACTION
        if (imeAction == EditorInfo.IME_ACTION_SEARCH) return true

        return false
    }

    /** True for packages that are permanently blocked from typing capture and cannot be un-excluded. */
    fun isHardBlockedTypingPackage(packageName: String?): Boolean =
        isSensitivePackage(packageName) || isFinanceOrPaymentPackage(packageName)

    /**
     * Hard circuit breaker for local next-word bigram learning.
     * Fails closed on null, password fields, incognito (`IME_FLAG_NO_PERSONALIZED_LEARNING`),
     * password managers/authenticators, finance/payment apps, and sensitive hints/labels.
     */
    fun isPredictionLearningBlocked(info: EditorInfo?): Boolean {
        if (info == null) return true
        return isPredictionLearningBlocked(EditorSignal.from(info))
    }

    fun isPredictionLearningBlocked(
        signal: EditorSignal?,
        extraBlockedPackages: Set<String> = emptySet(),
    ): Boolean {
        if (signal == null) return true
        if (isAiBlocked(signal, extraBlockedPackages)) return true
        if (isFinanceOrPaymentPackage(signal.packageName)) return true
        return false
    }

    fun isFinanceOrPaymentPackage(packageName: String?): Boolean {
        val normalized = packageName?.trim()?.lowercase(Locale.US) ?: return false
        if (normalized.isEmpty()) return false
        return normalized in DEFAULT_FINANCE_PAYMENT_PACKAGES
    }

    fun isPasswordInputType(inputType: Int): Boolean {
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputClass) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    fun isSensitivePackage(
        packageName: String?,
        extraBlockedPackages: Set<String> = emptySet(),
    ): Boolean {
        val normalized = packageName?.trim()?.lowercase(Locale.US) ?: return false
        if (normalized.isEmpty()) return false
        if (normalized in SENSITIVE_PACKAGES) return true
        return extraBlockedPackages.any { it.trim().lowercase(Locale.US) == normalized }
    }

    fun hasSensitiveHintOrLabel(text: CharSequence?): Boolean {
        if (text.isNullOrBlank()) return false
        val raw = text.toString()
        for (kw in SENSITIVE_ZH_KEYWORDS) {
            if (raw.contains(kw)) return true
        }
        val lower = raw.lowercase(Locale.US)
        for (phrase in SENSITIVE_EN_PHRASES) {
            if (lower.contains(phrase)) return true
        }
        return SENSITIVE_SHORT_TOKEN_REGEX.containsMatchIn(raw)
    }

    /** Maps a local package name to a coarse scene label; raw package names are never sent to cloud APIs. */
    fun resolveAppScene(packageName: String?): AppScene {
        val normalized = packageName?.trim()?.lowercase(Locale.US) ?: return AppScene.GENERAL
        if (normalized.isEmpty()) return AppScene.GENERAL
        return when (normalized) {
            in CHAT_PACKAGES -> AppScene.CHAT
            in EMAIL_PACKAGES -> AppScene.EMAIL
            in NOTE_PACKAGES -> AppScene.NOTE
            in CODE_PACKAGES -> AppScene.CODE
            in BROWSER_PACKAGES -> AppScene.BROWSER
            else -> AppScene.GENERAL
        }
    }
}
