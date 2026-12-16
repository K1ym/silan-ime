package io.silan.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build

enum class KeyboardSkinId {
    /** Direction A: Paper Elevated (素笺浮键). */
    PAPER_ELEVATED,
}

enum class FirstCandidateStyle {
    /** Deep ink 500 + centered 16x2dp cobalt bar underneath (Direction A). */
    UNDERLINE_BAR,

    /** Reserved for future Direction B (pill background behind the first candidate). */
    PILL_BG,
}

/** Shape and surface rules owned by a replaceable keyboard skin. */
data class SkinStyle(
    val keyCornerRadiusDp: Float,
    val keyBorderWidthDp: Float,
    val keyShadowRadiusDp: Float,
    val keyShadowOffsetYDp: Float,
    val fnHasShadow: Boolean,
    val firstCandidateStyle: FirstCandidateStyle,
)

/**
 * Resolved color and surface tokens for one light/dark variant of a [KeyboardSkin].
 * All visual colors come from this structure so future skins (e.g. Direction B) can be swapped
 * in without modifying view drawing code.
 */
data class Palette(
    val kb: Int,
    val candBg: Int,
    val preeditBg: Int,
    val key: Int,
    val fn: Int,
    val fnInk: Int,
    val keyPressed: Int,
    val fnPressed: Int,
    val ink: Int,
    val ink2: Int,
    val hintInk: Int,
    val btn: Int,
    val btnInk: Int,
    val accent: Int,
    val keyBorder: Int,
    val fnBorder: Int,
    val keyShadow: Int,
    val topBorder: Int,
    val candDivider: Int,
    val preeditDivider: Int,
    val candSep: Int,
    val spaceDash: Int,
    val popupShadow: Int,
    val accentSoft: Int,
    val accentBorder: Int,
    val errorInk: Int,
    val errorSoft: Int,
    val errorBorder: Int,
    val warnInk: Int,
    val warnSoft: Int,
    val skeleton: Int,
    val btnDisabled: Int,
    val btnDisabledInk: Int,
    val style: SkinStyle,
) {
    companion object {
        fun of(context: Context, skin: KeyboardSkin = KeyboardSkin.DEFAULT): Palette {
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return skin.resolve(isDark = night == Configuration.UI_MODE_NIGHT_YES)
        }
    }
}

/** Complete replaceable visual skin (light + dark palettes plus surface style). */
data class KeyboardSkin(
    val id: KeyboardSkinId,
    val style: SkinStyle,
    val light: Palette,
    val dark: Palette,
) {
    fun resolve(isDark: Boolean): Palette = if (isDark) dark else light

    companion object {
        private val PAPER_STYLE = SkinStyle(
            keyCornerRadiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
            keyBorderWidthDp = FeelDimens.KEY_BORDER_WIDTH_DP,
            keyShadowRadiusDp = FeelDimens.KEY_SHADOW_RADIUS_DP,
            keyShadowOffsetYDp = FeelDimens.KEY_SHADOW_OFFSET_Y_DP,
            fnHasShadow = false,
            firstCandidateStyle = FirstCandidateStyle.UNDERLINE_BAR,
        )

        /** Approved default skin: Direction A (素笺浮键). */
        val PAPER_ELEVATED = KeyboardSkin(
            id = KeyboardSkinId.PAPER_ELEVATED,
            style = PAPER_STYLE,
            light = Palette(
                kb = 0xFFF1F1F4.toInt(),
                candBg = 0xFFF1F1F4.toInt(),
                preeditBg = 0xFFF7F7F8.toInt(),
                key = 0xFFFFFFFF.toInt(),
                fn = 0xFFE6E6EA.toInt(),
                fnInk = 0xFF18181B.toInt(),
                keyPressed = 0xFFE4E4E8.toInt(),
                fnPressed = 0xFFD8D8DE.toInt(),
                ink = 0xFF18181B.toInt(),
                ink2 = 0xFF636369.toInt(),
                hintInk = 0xFF8E8E95.toInt(),
                btn = 0xFF18181B.toInt(),
                btnInk = 0xFFFFFFFF.toInt(),
                accent = 0xFF2F5FA8.toInt(),
                keyBorder = 0x1418181B, // rgba(24, 24, 27, 0.08)
                fnBorder = 0x0F18181B, // rgba(24, 24, 27, 0.06)
                keyShadow = 0x0F18181B, // subtle diffuse lift
                topBorder = 0x1418181B, // rgba(24, 24, 27, 0.08)
                candDivider = 0x0F18181B, // rgba(24, 24, 27, 0.06)
                preeditDivider = 0x0F18181B, // rgba(24, 24, 27, 0.06)
                candSep = 0x1A18181B, // rgba(24, 24, 27, 0.10)
                spaceDash = 0x2E18181B, // rgba(24, 24, 27, 0.18)
                popupShadow = 0x1F18181B, // rgba(24, 24, 27, 0.12)
                accentSoft = 0x1A2F5FA8, // rgba(47, 95, 168, 0.10)
                accentBorder = 0x402F5FA8, // rgba(47, 95, 168, 0.25)
                errorInk = 0xFFB9382C.toInt(),
                errorSoft = 0x14B9382C, // rgba(185, 56, 44, 0.08)
                errorBorder = 0x40B9382C, // rgba(185, 56, 44, 0.25)
                warnInk = 0xFF9A6518.toInt(),
                warnSoft = 0x16C88A2E, // rgba(200, 138, 46, 0.09)
                skeleton = 0xFFE4E4E8.toInt(),
                btnDisabled = 0xFFD4D4DA.toInt(),
                btnDisabledInk = 0xFF8E8E95.toInt(),
                style = PAPER_STYLE,
            ),
            dark = Palette(
                kb = 0xFF161618.toInt(),
                candBg = 0xFF161618.toInt(),
                preeditBg = 0xFF1B1B1F.toInt(),
                key = 0xFF242428.toInt(),
                fn = 0xFF1D1D21.toInt(),
                fnInk = 0xFFC8C8CE.toInt(),
                keyPressed = 0xFF313138.toInt(),
                fnPressed = 0xFF2A2A31.toInt(),
                ink = 0xFFF2F2F4.toInt(),
                ink2 = 0xFF9C9CA4.toInt(),
                hintInk = 0xFF71717A.toInt(),
                btn = 0xFFF4F4F5.toInt(),
                btnInk = 0xFF161618.toInt(),
                accent = 0xFF7AA7EB.toInt(),
                keyBorder = 0x0FFFFFFF, // rgba(255, 255, 255, 0.06)
                fnBorder = 0x0AFFFFFF, // rgba(255, 255, 255, 0.04)
                keyShadow = 0x00000000,
                topBorder = 0x12FFFFFF, // rgba(255, 255, 255, 0.07)
                candDivider = 0x0FFFFFFF, // rgba(255, 255, 255, 0.06)
                preeditDivider = 0x0DFFFFFF, // rgba(255, 255, 255, 0.05)
                candSep = 0x1AFFFFFF, // rgba(255, 255, 255, 0.10)
                spaceDash = 0x38FFFFFF, // rgba(255, 255, 255, 0.22)
                popupShadow = 0x66000000, // rgba(0, 0, 0, 0.40)
                accentSoft = 0x297AA7EB, // rgba(122, 167, 235, 0.16)
                accentBorder = 0x4D7AA7EB, // rgba(122, 167, 235, 0.30)
                errorInk = 0xFFE57368.toInt(),
                errorSoft = 0x24E57368, // rgba(229, 115, 104, 0.14)
                errorBorder = 0x4DE57368, // rgba(229, 115, 104, 0.30)
                warnInk = 0xFFE0B262.toInt(),
                warnSoft = 0x24E0B262, // rgba(224, 178, 98, 0.14)
                skeleton = 0xFF313138.toInt(),
                btnDisabled = 0xFF2C2C32.toInt(),
                btnDisabledInk = 0xFF63636B.toInt(),
                style = PAPER_STYLE,
            ),
        )

        val DEFAULT: KeyboardSkin = PAPER_ELEVATED

        fun byId(id: KeyboardSkinId): KeyboardSkin = when (id) {
            KeyboardSkinId.PAPER_ELEVATED -> PAPER_ELEVATED
        }
    }
}

/** System font weights strictly limited to 400 (regular) and 500 (medium). */
object ImeTypefaces {
    val regular: Typeface by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, 400, false)
        } else {
            Typeface.create("sans-serif", Typeface.NORMAL)
        }
    }

    val medium: Typeface by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, 500, false)
        } else {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
    }
}
