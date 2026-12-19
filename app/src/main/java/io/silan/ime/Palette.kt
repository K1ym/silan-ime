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
    val isDark: Boolean = false,
    val successInk: Int = 0xFF437746.toInt(),
    val successSoft: Int = 0x14437746,
    val surfaceCanvas: Int = 0xFFFFFFFF.toInt(),
    val surfaceSubtle: Int = 0xFFF5F5F6.toInt(),
    val surfaceBorder: Int = 0xFFE2E2E5.toInt(),
    val chatUserBubble: Int = 0xFFECECEF.toInt(),
    val chatUserBorder: Int = 0x14111113,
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
                preeditBg = 0xFFF5F5F6.toInt(),
                key = 0xFFFFFFFF.toInt(),
                fn = 0xFFE6E6EA.toInt(),
                fnInk = 0xFF111113.toInt(),
                keyPressed = 0xFFE4E4E8.toInt(),
                fnPressed = 0xFFD8D8DE.toInt(),
                ink = 0xFF111113.toInt(),
                ink2 = 0xFF52525B.toInt(),
                hintInk = 0xFF71717A.toInt(),
                btn = 0xFF111113.toInt(),
                btnInk = 0xFFFFFFFF.toInt(),
                accent = 0xFF2F5FA8.toInt(),
                keyBorder = 0x14111113, // rgba(17, 17, 19, 0.08)
                fnBorder = 0x0F111113, // rgba(17, 17, 19, 0.06)
                keyShadow = 0x0F111113, // subtle diffuse lift
                topBorder = 0x14111113, // rgba(17, 17, 19, 0.08)
                candDivider = 0x0F111113, // rgba(17, 17, 19, 0.06)
                preeditDivider = 0x0F111113, // rgba(17, 17, 19, 0.06)
                candSep = 0x1A111113, // rgba(17, 17, 19, 0.10)
                spaceDash = 0x2E111113, // rgba(17, 17, 19, 0.18)
                popupShadow = 0x1F111113, // rgba(17, 17, 19, 0.12)
                accentSoft = 0x1A2F5FA8, // rgba(47, 95, 168, 0.10)
                accentBorder = 0x402F5FA8, // rgba(47, 95, 168, 0.25)
                errorInk = 0xFFAB4235.toInt(), // brand brick-600
                errorSoft = 0x14AB4235, // rgba(171, 66, 53, 0.08)
                errorBorder = 0x40AB4235, // rgba(171, 66, 53, 0.25)
                warnInk = 0xFF745002.toInt(), // brand ochre-600 (WCAG AA light text)
                warnSoft = 0x18C8963E, // rgba(200, 150, 62, 0.09)
                skeleton = 0xFFE4E4E8.toInt(),
                btnDisabled = 0xFFD4D4DA.toInt(),
                btnDisabledInk = 0xFF71717A.toInt(),
                style = PAPER_STYLE,
                isDark = false,
                successInk = 0xFF437746.toInt(), // brand moss-600
                successSoft = 0x14437746,
                surfaceCanvas = 0xFFFFFFFF.toInt(),
                surfaceSubtle = 0xFFF5F5F6.toInt(),
                surfaceBorder = 0xFFE2E2E5.toInt(),
                chatUserBubble = 0xFFE8E8EC.toInt(),
                chatUserBorder = 0x14111113,
            ),
            dark = Palette(
                kb = 0xFF121214.toInt(), // brand dark sidebar/chrome
                candBg = 0xFF121214.toInt(),
                preeditBg = 0xFF18181B.toInt(),
                key = 0xFF222226.toInt(),
                fn = 0xFF18181B.toInt(),
                fnInk = 0xFFD4D4D8.toInt(),
                keyPressed = 0xFF2E2E34.toInt(),
                fnPressed = 0xFF26262C.toInt(),
                ink = 0xFFF4F4F5.toInt(), // brand neutral-100
                ink2 = 0xFFA1A1AA.toInt(), // brand neutral-500
                hintInk = 0xFF71717A.toInt(), // brand neutral-600
                btn = 0xFFF4F4F5.toInt(),
                btnInk = 0xFF0E0E0F.toInt(),
                accent = 0xFF95B9F1.toInt(), // brand cobalt-300 (dark primary accent)
                keyBorder = 0x12FFFFFF, // rgba(255, 255, 255, 0.07)
                fnBorder = 0x0AFFFFFF, // rgba(255, 255, 255, 0.04)
                keyShadow = 0x00000000,
                topBorder = 0x14FFFFFF, // rgba(255, 255, 255, 0.08)
                candDivider = 0x12FFFFFF, // rgba(255, 255, 255, 0.07)
                preeditDivider = 0x0DFFFFFF, // rgba(255, 255, 255, 0.05)
                candSep = 0x1AFFFFFF, // rgba(255, 255, 255, 0.10)
                spaceDash = 0x38FFFFFF, // rgba(255, 255, 255, 0.22)
                popupShadow = 0x66000000, // rgba(0, 0, 0, 0.40)
                accentSoft = 0x2695B9F1, // rgba(149, 185, 241, 0.15)
                accentBorder = 0x4D95B9F1, // rgba(149, 185, 241, 0.30)
                errorInk = 0xFFEA998B.toInt(), // brand brick-300
                errorSoft = 0x24EA998B, // rgba(234, 153, 139, 0.14)
                errorBorder = 0x4DEA998B, // rgba(234, 153, 139, 0.30)
                warnInk = 0xFFE2B66D.toInt(), // brand ochre-300
                warnSoft = 0x24E2B66D, // rgba(226, 182, 109, 0.14)
                skeleton = 0xFF2A2A30.toInt(),
                btnDisabled = 0xFF28282E.toInt(),
                btnDisabledInk = 0xFF71717A.toInt(),
                style = PAPER_STYLE,
                isDark = true,
                successInk = 0xFF9BC99B.toInt(), // brand moss-300
                successSoft = 0x249BC99B,
                surfaceCanvas = 0xFF0E0E0F.toInt(), // brand obsidian
                surfaceSubtle = 0xFF18181B.toInt(),
                surfaceBorder = 0xFF242428.toInt(),
                chatUserBubble = 0xFF27272D.toInt(),
                chatUserBorder = 0x14FFFFFF,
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
