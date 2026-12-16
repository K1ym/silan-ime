package io.silan.ime

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SymbolsAndNumpadLayoutTest {
    private fun allCodes(rows: List<KeyRow>): Set<String> =
        rows.flatMap { it.keys }.map { it.code }.toSet()

    private fun keyCount(rows: List<KeyRow>): Int =
        rows.sumOf { it.keys.size }

    @Test
    fun symbolPagesHaveExpectedRowCountsKeyCountsAndNavigationKeys() {
        for (zh in listOf(true, false)) {
            val page1 = Layouts.symbols(zh = zh, returnLabel = "换行", page = 0)
            val page2 = Layouts.symbols(zh = zh, returnLabel = "换行", page = 1)

            assertEquals(4, page1.size)
            assertEquals(4, page2.size)
            assertEquals(33, keyCount(page1))
            assertEquals(if (zh) 34 else 33, keyCount(page2))

            // Page 1 shows "1/2" toggle and "123" numpad launcher.
            val p1Toggle = page1[2].keys.first()
            assertEquals("sym_page", p1Toggle.code)
            assertEquals("1/2", p1Toggle.label)
            assertTrue(page1[3].keys.any { it.code == "numpad" && it.label == "123" })

            // Page 2 shows "2/2" toggle and "123" numpad launcher.
            val p2Toggle = page2[2].keys.first()
            assertEquals("sym_page", p2Toggle.code)
            assertEquals("2/2", p2Toggle.label)
            assertTrue(page2[3].keys.any { it.code == "numpad" && it.label == "123" })

            // Page 1 top two rows stay identical to the original symbol layout.
            assertEquals("1234567890", page1[0].keys.joinToString("") { it.code })
            assertEquals("-/:;()¥@“”", page1[1].keys.joinToString("") { it.code })
        }
    }

    @Test
    fun allRequiredAsciiSymbolsAreReachableOnEnSymbolPages() {
        val enCodes = allCodes(Layouts.symbols(zh = false, returnLabel = "换行", page = 0)) +
            allCodes(Layouts.symbols(zh = false, returnLabel = "换行", page = 1))

        val requiredAscii = listOf(
            "#", "%", "&", "*", "+", "=", "_", "<", ">",
            "[", "]", "{", "}", "|", "~", "\\", "^", "$", "@", "`",
        )
        for (sym in requiredAscii) {
            assertTrue("Missing required ASCII symbol '$sym' on EN symbol pages", sym in enCodes)
        }
    }

    @Test
    fun allRequiredChineseSymbolsAreReachableOnZhSymbolPages() {
        val zhCodes = allCodes(Layouts.symbols(zh = true, returnLabel = "换行", page = 0)) +
            allCodes(Layouts.symbols(zh = true, returnLabel = "换行", page = 1))

        val requiredChinese = listOf(
            "……", "——", "、", "·",
            "《", "》", "「", "」", "『", "』", "【", "】", "￥",
        )
        for (sym in requiredChinese) {
            assertTrue("Missing required Chinese symbol '$sym' on ZH symbol pages", sym in zhCodes)
        }
    }

    @Test
    fun numpadLayoutsHaveExpectedKeysAndLargeDigits() {
        val standard = Layouts.numpad(variant = NumpadVariant.NUMBER, zh = true, returnLabel = "完成")
        assertEquals(4, standard.size)
        assertEquals(16, keyCount(standard))
        val standardCodes = allCodes(standard)
        for (expected in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", ".", "del", "-", ",", "ret", "numpad_back")) {
            assertTrue("Missing '$expected' in NUMBER numpad", expected in standardCodes)
        }
        assertEquals("返回", standard[3].keys.first { it.code == "numpad_back" }.label)

        val enStandard = Layouts.numpad(variant = NumpadVariant.NUMBER, zh = false, returnLabel = "完成")
        assertEquals("ABC", enStandard[3].keys.first { it.code == "numpad_back" }.label)

        val phone = Layouts.numpad(variant = NumpadVariant.PHONE, zh = true, returnLabel = "完成")
        assertEquals(4, phone.size)
        assertEquals(20, keyCount(phone))
        val phoneCodes = allCodes(phone)
        for (expected in listOf("+", "*", "#", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0", ".", "del", "-", ",", "ret", "numpad_back", "space")) {
            assertTrue("Missing '$expected' in PHONE numpad", expected in phoneCodes)
        }

        val datetime = Layouts.numpad(variant = NumpadVariant.DATETIME, zh = true, returnLabel = "完成")
        assertEquals(4, datetime.size)
        assertEquals(16, keyCount(datetime))

        // Numpad digit keys are significantly wider than standard QWERTY letter keys on phone portrait.
        val density = 2f
        val width = 412f * density
        val spec = resolveKeyboardLayoutSpec(412, isLandscape = false)
        val letterPlaced = layoutKeyRows(
            rows = Layouts.letters(zh = true, returnLabel = "换行"),
            width = width,
            rowHeight = spec.rowHeightDp * density,
            gapX = spec.gapXDp * density,
            gapY = spec.gapYDp * density,
            padX = spec.padXDp * density,
            padTop = spec.padTopDp * density,
        )
        val numpadPlaced = layoutKeyRows(
            rows = standard,
            width = width,
            rowHeight = spec.rowHeightDp * density,
            gapX = spec.gapXDp * density,
            gapY = spec.gapYDp * density,
            padX = spec.padXDp * density,
            padTop = spec.padTopDp * density,
        )
        val letterWidth = letterPlaced.first { it.key.code == "q" }.rect.width
        val digitWidth = numpadPlaced.first { it.key.code == "5" }.rect.width
        assertTrue("Expected numpad digit ($digitWidth) > 2x letter width ($letterWidth)", digitWidth > letterWidth * 2f)
    }

    @Test
    fun inputTypeSelectsNumpadForNumberPhoneAndDatetimeOnly() {
        val numberTypes = listOf(
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        )
        for (type in numberTypes) {
            val profile = resolveInputFieldProfile(type)
            assertTrue("Expected numpad for 0x${type.toString(16)}", profile.startInNumpad)
            assertEquals(NumpadVariant.NUMBER, profile.numpadVariant)
        }

        val phoneProfile = resolveInputFieldProfile(InputType.TYPE_CLASS_PHONE)
        assertTrue(phoneProfile.startInNumpad)
        assertEquals(NumpadVariant.PHONE, phoneProfile.numpadVariant)

        for (dtType in listOf(
            InputType.TYPE_CLASS_DATETIME,
            InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_DATE,
            InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME,
        )) {
            val profile = resolveInputFieldProfile(dtType)
            assertTrue("Expected numpad for datetime 0x${dtType.toString(16)}", profile.startInNumpad)
            assertEquals(NumpadVariant.DATETIME, profile.numpadVariant)
        }

        for (nonNumpad in listOf(
            0,
            InputType.TYPE_CLASS_TEXT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )) {
            val profile = resolveInputFieldProfile(nonNumpad)
            assertFalse("Expected no numpad for 0x${nonNumpad.toString(16)}", profile.startInNumpad)
            assertNull(profile.numpadVariant)
        }
    }
}
