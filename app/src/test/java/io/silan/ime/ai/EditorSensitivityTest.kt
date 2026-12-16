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
}
