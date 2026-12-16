package io.silan.ime.ai

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSensitivityTest {

    @Test
    fun nullEditorInfoFailsClosed() {
        assertTrue(EditorSensitivity.isAiBlocked(null))
        assertTrue(EditorSensitivity.isCompletionBlocked(null))
        assertTrue(EditorSensitivity.isVoiceBlocked(null))
        assertFalse(EditorSensitivity.isAiAllowedForEditor(null))
        assertFalse(EditorSensitivity.isCompletionAllowedForEditor(null))
        assertFalse(EditorSensitivity.isVoiceAllowedForEditor(null))
        assertFalse(EditorSensitivity.isVoicePolishAllowed(null))
    }

    @Test
    fun blocksAllPasswordVariantsIncludingNumberPassword() {
        val passwordTypes = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        for (type in passwordTypes) {
            val signal = EditorSignal(inputType = type, packageName = "com.tencent.mm")
            assertTrue("Expected password type $type blocked for AI", EditorSensitivity.isAiBlocked(signal))
            assertTrue("Expected password type $type blocked for completion", EditorSensitivity.isCompletionBlocked(signal))
        }
    }

    @Test
    fun blocksIncognitoFlag() {
        val signal = EditorSignal(
            inputType = InputType.TYPE_CLASS_TEXT,
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING,
            packageName = "org.telegram.messenger",
        )
        assertTrue(EditorSensitivity.isAiBlocked(signal))
        assertTrue(EditorSensitivity.isCompletionBlocked(signal))
    }

    @Test
    fun blocksSensitiveHintsAndAvoidsFalsePositives() {
        val sensitiveHints = listOf(
            "请输入密码",
            "短信验证码",
            "6位数字动态码",
            "身份证号",
            "银行卡号",
            "信用卡安全码",
            "助记词",
            "Enter password",
            "One-time passcode",
            "SMS OTP",
            "Enter PIN",
            "请输入PIN",
            "Card CVV",
            "CVC code",
            "2FA token",
        )
        for (hint in sensitiveHints) {
            val signal = EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = hint)
            assertTrue("Expected hint '$hint' to block AI", EditorSensitivity.isAiBlocked(signal))
            val labelSignal = EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, label = hint)
            assertTrue("Expected label '$hint' to block AI", EditorSensitivity.isAiBlocked(labelSignal))
        }

        val benignHints = listOf(
            "说点什么…",
            "Your opinion",
            "Start typing here",
            "Photo caption",
            "Shipping address",
            "Laptop model",
        )
        for (hint in benignHints) {
            val signal = EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = hint)
            assertFalse("Did not expect benign hint '$hint' to block AI", EditorSensitivity.isAiBlocked(signal))
            assertFalse("Did not expect benign hint '$hint' to block completion", EditorSensitivity.isCompletionBlocked(signal))
        }
    }

    @Test
    fun blocksPasswordManagerAndAuthenticatorPackages() {
        val blockedPackages = listOf(
            "com.onepassword.android",
            "com.x8bit.bitwarden",
            "com.kunzisoft.keepass.free",
            "com.google.android.apps.authenticator2",
            "com.beemdevelopment.aegis",
        )
        for (pkg in blockedPackages) {
            val signal = EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = pkg)
            assertTrue("Expected $pkg blocked", EditorSensitivity.isAiBlocked(signal))
            assertTrue("Expected $pkg blocked for completion", EditorSensitivity.isCompletionBlocked(signal))
        }

        val customBlocked = EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.example.vault")
        assertTrue(EditorSensitivity.isAiBlocked(customBlocked, extraBlockedPackages = setOf("com.example.vault")))
    }

    @Test
    fun blocksCompletionOnlyFieldsWhileAllowingManualAi() {
        val completionOnlyBlocked = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_PHONE),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER),
            EditorSignal(inputType = InputType.TYPE_CLASS_DATETIME),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_FILTER),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, imeOptions = EditorInfo.IME_ACTION_SEARCH),
        )
        for (signal in completionOnlyBlocked) {
            assertFalse("Manual AI should remain allowed for $signal", EditorSensitivity.isAiBlocked(signal))
            assertTrue("Auto completion should be blocked for $signal", EditorSensitivity.isCompletionBlocked(signal))
        }
    }

    @Test
    fun mapsPackageNamesToCoarseLocalAppScenes() {
        assertEquals(AppScene.CHAT, EditorSensitivity.resolveAppScene("com.tencent.mm"))
        assertEquals(AppScene.CHAT, EditorSensitivity.resolveAppScene("com.ss.android.lark"))
        assertEquals(AppScene.EMAIL, EditorSensitivity.resolveAppScene("com.google.android.gm"))
        assertEquals(AppScene.NOTE, EditorSensitivity.resolveAppScene("md.obsidian"))
        assertEquals(AppScene.CODE, EditorSensitivity.resolveAppScene("com.termux"))
        assertEquals(AppScene.BROWSER, EditorSensitivity.resolveAppScene("com.android.chrome"))
        assertEquals(AppScene.GENERAL, EditorSensitivity.resolveAppScene("com.some.private.medical.app"))
        assertEquals(AppScene.GENERAL, EditorSensitivity.resolveAppScene(null))
        assertEquals(AppScene.GENERAL, EditorSensitivity.resolveAppScene(""))
    }

    @Test
    fun voiceLayeredCircuitBreakerBlocksSensitiveAndRestrictsIncognitoToLocalOnly() {
        val normal = EditorSignal(
            inputType = InputType.TYPE_CLASS_TEXT,
            packageName = "com.tencent.mm",
            hintText = "说点什么…",
        )
        assertFalse(EditorSensitivity.isVoiceBlocked(normal))
        assertTrue(EditorSensitivity.isVoicePolishAllowed(normal))

        // Incognito allows on-device offline ASR, but hard-blocks cloud polish.
        val incognito = EditorSignal(
            inputType = InputType.TYPE_CLASS_TEXT,
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING,
            packageName = "org.telegram.messenger",
        )
        assertTrue(EditorSensitivity.isIncognito(incognito))
        assertFalse(EditorSensitivity.isVoiceBlocked(incognito))
        assertFalse(EditorSensitivity.isVoicePolishAllowed(incognito))

        // Passwords, password managers, and sensitive hints block ALL voice input.
        val blocked = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.onepassword.android"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = "请输入短信验证码"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, label = "Enter PIN"),
        )
        for (signal in blocked) {
            assertTrue("Expected voice blocked for $signal", EditorSensitivity.isVoiceBlocked(signal))
            assertFalse("Expected voice polish blocked for $signal", EditorSensitivity.isVoicePolishAllowed(signal))
        }
    }

    @Test
    fun typingCaptureCircuitBreakerBlocksSensitiveFinanceSpecialFieldsAndUserExclusions() {
        assertTrue(EditorSensitivity.isTypingCaptureBlocked(null as EditorInfo?))

        val allowed = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm"),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
                packageName = "md.obsidian",
            ),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = EditorInfo.IME_ACTION_SEND,
                packageName = "com.ss.android.lark",
            ),
        )
        for (signal in allowed) {
            assertFalse("Expected allowed for $signal", EditorSensitivity.isTypingCaptureBlocked(signal))
        }

        val hardBlocked = listOf(
            // Passwords & incognito
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, packageName = "com.tencent.mm"),
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, packageName = "com.tencent.mm"),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING,
                packageName = "com.tencent.mm",
            ),
            // Password managers & sensitive hints
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.onepassword.android"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, hintText = "请输入验证码"),
            // Finance / payment apps (case-insensitive package matching)
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.eg.android.AlipayGphone"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.unionpay"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.icbc"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "cmb.pb"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.paypal.android.p2pmobile"),
            // Numeric / phone / datetime / URI / email / search
            EditorSignal(inputType = InputType.TYPE_CLASS_NUMBER, packageName = "com.tencent.mm"),
            EditorSignal(inputType = InputType.TYPE_CLASS_PHONE, packageName = "com.tencent.mm"),
            EditorSignal(inputType = InputType.TYPE_CLASS_DATETIME, packageName = "com.tencent.mm"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, packageName = "com.android.chrome"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, packageName = "com.google.android.gm"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, packageName = "com.android.chrome"),
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, imeOptions = EditorInfo.IME_ACTION_SEARCH, packageName = "com.tencent.mm"),
        )
        for (signal in hardBlocked) {
            assertTrue("Expected typing capture blocked for $signal", EditorSensitivity.isTypingCaptureBlocked(signal))
        }

        // User exclusion blocks any chosen package; hard-blocked packages remain protected regardless.
        val chat = EditorSignal(inputType = InputType.TYPE_CLASS_TEXT, packageName = "com.tencent.mm")
        assertTrue(EditorSensitivity.isTypingCaptureBlocked(chat, userExcludedPackages = setOf("com.tencent.mm")))
        assertTrue(EditorSensitivity.isHardBlockedTypingPackage("com.eg.android.AlipayGphone"))
        assertTrue(EditorSensitivity.isHardBlockedTypingPackage("com.onepassword.android"))
        assertFalse(EditorSensitivity.isHardBlockedTypingPackage("com.tencent.mm"))
    }
}
