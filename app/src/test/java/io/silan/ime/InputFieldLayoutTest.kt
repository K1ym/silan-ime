package io.silan.ime

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputFieldLayoutTest {
    @Test
    fun inputTypeMasksMatchAndroidSdkConstants() {
        assertEquals(InputType.TYPE_MASK_CLASS, InputTypeMasks.MASK_CLASS)
        assertEquals(InputType.TYPE_MASK_VARIATION, InputTypeMasks.MASK_VARIATION)
        assertEquals(InputType.TYPE_CLASS_TEXT, InputTypeMasks.CLASS_TEXT)
        assertEquals(InputType.TYPE_CLASS_NUMBER, InputTypeMasks.CLASS_NUMBER)
        assertEquals(InputType.TYPE_CLASS_PHONE, InputTypeMasks.CLASS_PHONE)
        assertEquals(InputType.TYPE_CLASS_DATETIME, InputTypeMasks.CLASS_DATETIME)
        assertEquals(InputType.TYPE_TEXT_VARIATION_URI, InputTypeMasks.VARIATION_URI)
        assertEquals(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputTypeMasks.VARIATION_EMAIL_ADDRESS)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputTypeMasks.VARIATION_PASSWORD)
        assertEquals(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputTypeMasks.VARIATION_VISIBLE_PASSWORD)
        assertEquals(InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputTypeMasks.VARIATION_WEB_EMAIL_ADDRESS)
        assertEquals(InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputTypeMasks.VARIATION_WEB_PASSWORD)
        assertEquals(InputType.TYPE_NUMBER_VARIATION_PASSWORD, InputTypeMasks.VARIATION_NUMBER_PASSWORD)
        assertEquals(InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, InputTypeMasks.TEXT_FLAG_CAP_CHARACTERS)
        assertEquals(InputType.TYPE_TEXT_FLAG_CAP_WORDS, InputTypeMasks.TEXT_FLAG_CAP_WORDS)
        assertEquals(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, InputTypeMasks.TEXT_FLAG_CAP_SENTENCES)
    }

    @Test
    fun resolvesEmailUriPasswordAndStandardInputProfiles() {
        val plain = resolveInputFieldProfile(InputType.TYPE_CLASS_TEXT)
        assertFalse(plain.startInSymbols)
        assertTrue(plain.startInZh)
        assertFalse(plain.isPassword)
        assertEquals(BottomRowVariant.DEFAULT, plain.bottomRowVariant)

        for (emailType in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        )) {
            val profile = resolveInputFieldProfile(emailType)
            assertFalse(profile.startInSymbols)
            assertFalse(profile.startInZh)
            assertFalse(profile.isPassword)
            assertEquals(BottomRowVariant.EMAIL, profile.bottomRowVariant)
        }

        val uri = resolveInputFieldProfile(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        assertFalse(uri.startInSymbols)
        assertFalse(uri.startInZh)
        assertFalse(uri.isPassword)
        assertEquals(BottomRowVariant.URI, uri.bottomRowVariant)

        for (pwdType in listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) {
            val profile = resolveInputFieldProfile(pwdType)
            assertFalse(profile.startInSymbols)
            assertFalse(profile.startInZh)
            assertTrue(profile.isPassword)
            assertEquals(BottomRowVariant.DEFAULT, profile.bottomRowVariant)
        }

        val number = resolveInputFieldProfile(InputType.TYPE_CLASS_NUMBER)
        assertFalse(number.startInSymbols)
        assertTrue(number.startInNumpad)
        assertEquals(NumpadVariant.NUMBER, number.numpadVariant)
        assertTrue(number.startInZh)
        assertFalse(number.isPassword)
        assertEquals(BottomRowVariant.DEFAULT, number.bottomRowVariant)

        val numberPwd = resolveInputFieldProfile(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        assertFalse(numberPwd.startInSymbols)
        assertTrue(numberPwd.startInNumpad)
        assertEquals(NumpadVariant.NUMBER, numberPwd.numpadVariant)
        assertFalse(numberPwd.startInZh)
        assertTrue(numberPwd.isPassword)
        assertEquals(BottomRowVariant.DEFAULT, numberPwd.bottomRowVariant)

        val phone = resolveInputFieldProfile(InputType.TYPE_CLASS_PHONE)
        assertFalse(phone.startInSymbols)
        assertTrue(phone.startInNumpad)
        assertEquals(NumpadVariant.PHONE, phone.numpadVariant)
        assertTrue(phone.startInZh)
        assertFalse(phone.isPassword)
        assertEquals(BottomRowVariant.DEFAULT, phone.bottomRowVariant)

        val datetime = resolveInputFieldProfile(InputType.TYPE_CLASS_DATETIME)
        assertFalse(datetime.startInSymbols)
        assertTrue(datetime.startInNumpad)
        assertEquals(NumpadVariant.DATETIME, datetime.numpadVariant)
        assertTrue(datetime.startInZh)
        assertFalse(datetime.isPassword)
        assertEquals(BottomRowVariant.DEFAULT, datetime.bottomRowVariant)
    }

    @Test
    fun emailAndUriBottomRowPlacesAuxKeysNextToSpaceInEnglishOnly() {
        val emailEn = Layouts.letters(zh = false, returnLabel = "完成", bottomRowVariant = BottomRowVariant.EMAIL)
        assertEquals(
            listOf("sym", "@", "space", ".com", "lang", "ret"),
            emailEn.last().keys.map { it.code },
        )

        val uriEn = Layouts.letters(zh = false, returnLabel = "前往", bottomRowVariant = BottomRowVariant.URI)
        assertEquals(
            listOf("sym", "/", "space", ".com", "lang", "ret"),
            uriEn.last().keys.map { it.code },
        )

        // Switching to Chinese mode restores the normal Chinese bottom row.
        val emailZh = Layouts.letters(zh = true, returnLabel = "换行", bottomRowVariant = BottomRowVariant.EMAIL)
        assertEquals(
            listOf("sym", "，", "space", "lang", "ret"),
            emailZh.last().keys.map { it.code },
        )
        val uriZh = Layouts.letters(zh = true, returnLabel = "换行", bottomRowVariant = BottomRowVariant.URI)
        assertEquals(
            listOf("sym", "，", "space", "lang", "ret"),
            uriZh.last().keys.map { it.code },
        )
    }

    @Test
    fun emailAndUriBottomRowLayoutsFitCleanlyAndHitTestOnPhoneAndSplitTablet() {
        val density = 2f
        val phoneSpec = resolveKeyboardLayoutSpec(412, isLandscape = false)
        val phoneW = 412f * density
        val phoneConfig = HitTestConfig(
            keyboardLeft = phoneSpec.padXDp * density,
            keyboardRight = phoneW - phoneSpec.padXDp * density,
            maxVerticalGapReach = phoneSpec.gapYDp * density,
            bottomRowTopAllowance = FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP * density,
            topEdgeTolerance = FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP * density,
            bottomEdgeTolerance = FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP * density,
            outerHorizontalTolerance = FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP * density,
        )

        for ((variant, auxCode) in listOf(BottomRowVariant.EMAIL to "@", BottomRowVariant.URI to "/")) {
            val placed = layoutKeyRows(
                rows = Layouts.letters(zh = false, returnLabel = "前往", bottomRowVariant = variant),
                width = phoneW,
                rowHeight = phoneSpec.rowHeightDp * density,
                gapX = phoneSpec.gapXDp * density,
                gapY = phoneSpec.gapYDp * density,
                padX = phoneSpec.padXDp * density,
                padTop = phoneSpec.padTopDp * density,
            )
            val aux = placed.first { it.key.code == auxCode }
            val space = placed.first { it.key.code == "space" }
            val com = placed.first { it.key.code == ".com" }

            assertTrue("$auxCode left of space", aux.rect.right < space.rect.left)
            assertTrue(".com right of space", space.rect.right < com.rect.left)
            assertTrue("space stays comfortably wide", space.rect.width > 90f * density)
            assertTrue(".com stays wide enough for label", com.rect.width > 48f * density)
            assertEquals(auxCode, hitTestKey(placed, aux.rect.centerX, aux.rect.centerY, phoneConfig)?.key?.code)
            assertEquals("space", hitTestKey(placed, space.rect.centerX, space.rect.centerY, phoneConfig)?.key?.code)
            assertEquals(".com", hitTestKey(placed, com.rect.centerX, com.rect.centerY, phoneConfig)?.key?.code)
        }

        // Tablet landscape split layout places @ / on left half and .com on right half with balanced bounds.
        val tabletSpec = resolveKeyboardLayoutSpec(800, isLandscape = true)
        val split = tabletSpec.split!!
        val tabletW = 1280f * density
        val splitParams = SplitLayoutParams(
            maxHalfWidth = split.maxHalfWidthDp * density,
            minCenterGap = split.minCenterGapDp * density,
            baseUnits = split.baseUnits,
        )
        val geom = computeSplitGeometry(tabletW, tabletSpec.padXDp * density, splitParams)!!
        val splitConfig = HitTestConfig(
            keyboardLeft = tabletSpec.padXDp * density,
            keyboardRight = tabletW - tabletSpec.padXDp * density,
            maxVerticalGapReach = tabletSpec.gapYDp * density,
            bottomRowTopAllowance = FeelDimens.HIT_BOTTOM_ROW_TOP_ALLOWANCE_DP * density,
            topEdgeTolerance = FeelDimens.HIT_TOP_EDGE_TOLERANCE_DP * density,
            bottomEdgeTolerance = FeelDimens.HIT_BOTTOM_EDGE_TOLERANCE_DP * density,
            outerHorizontalTolerance = FeelDimens.HIT_OUTER_HORIZONTAL_TOLERANCE_DP * density,
            splitCenterGapLeft = geom.leftEnd,
            splitCenterGapRight = geom.rightStart,
            splitInnerTolerance = split.innerEdgeToleranceDp * density,
        )
        val splitEmail = layoutKeyRows(
            rows = Layouts.letters(zh = false, returnLabel = "完成", bottomRowVariant = BottomRowVariant.EMAIL),
            width = tabletW,
            rowHeight = tabletSpec.rowHeightDp * density,
            gapX = tabletSpec.gapXDp * density,
            gapY = tabletSpec.gapYDp * density,
            padX = tabletSpec.padXDp * density,
            padTop = tabletSpec.padTopDp * density,
            split = splitParams,
        )
        val atKey = splitEmail.first { it.key.code == "@" }
        val comKey = splitEmail.first { it.key.code == ".com" }
        val spaces = splitEmail.filter { it.key.code == "space" }
        assertEquals(2, spaces.size)
        assertTrue(atKey.rect.right < geom.leftEnd)
        assertTrue(comKey.rect.left > geom.rightStart)
        assertEquals("@", hitTestKey(splitEmail, atKey.rect.centerX, atKey.rect.centerY, splitConfig)?.key?.code)
        assertEquals(".com", hitTestKey(splitEmail, comKey.rect.centerX, comKey.rect.centerY, splitConfig)?.key?.code)
    }

    @Test
    fun comKeyLongPressOffersTldsAndFitsInsideOverlay() {
        val tlds = LongPressMap.optionsFor(".com", zh = false)
        assertEquals(listOf(".cn", ".net", ".org", ".io"), tlds)
        assertEquals(".cn", LongPressMap.hintFor(".com", zh = false))
        assertTrue(LongPressMap.optionsFor(".com", zh = true).isEmpty())
        assertNull(LongPressMap.hintFor(".com", zh = true))

        val density = 2f
        val overlayW = 412f * density
        val comAnchor = KeyRect(left = 220f * density, top = 210f * density, right = 275f * density, bottom = 254f * density)
        val strip = computeLongPressStrip(
            options = tlds,
            anchor = comAnchor,
            overlayWidth = overlayW,
            cellWidth = FeelDimens.LONG_PRESS_MULTI_CHAR_ITEM_WIDTH_DP * density,
            cellHeight = FeelDimens.LONG_PRESS_ITEM_HEIGHT_DP * density,
            stripPad = FeelDimens.LONG_PRESS_STRIP_PAD_DP * density,
            offsetY = FeelDimens.LONG_PRESS_STRIP_OFFSET_Y_DP * density,
            edgeMargin = FeelDimens.PREVIEW_EDGE_MARGIN_DP * density,
        )
        assertNotNull(strip)
        strip!!
        assertEquals(4, strip.options.size)
        assertTrue(strip.stripRect.left >= FeelDimens.PREVIEW_EDGE_MARGIN_DP * density)
        assertTrue(strip.stripRect.right <= overlayW - FeelDimens.PREVIEW_EDGE_MARGIN_DP * density)
        assertEquals(".cn", strip.options[strip.defaultIndex])
        strip.cellRects.forEachIndexed { idx, cell ->
            assertEquals(idx, selectLongPressIndex(strip, cell.centerX))
        }
    }
}
