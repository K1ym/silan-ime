package io.silan.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Build

enum class KeyboardSkinId(val prefId: String, val label: String) {
    /** Flagship Liquid Glass skin aligned with Silan Canon C-B optical glass identity. */
    LIQUID_GLASS("liquid_glass", "液态玻璃"),

    /** Classic opaque Direction A: Paper Elevated (素笺浮键). */
    PAPER_ELEVATED("paper_elevated", "素笺浮键"),
    ;

    companion object {
        fun fromPrefId(id: String?): KeyboardSkinId =
            entries.firstOrNull { it.prefId == id } ?: LIQUID_GLASS
    }
}

enum class FirstCandidateStyle {
    /** Deep ink 500 + centered 16x2dp cobalt bar underneath. */
    UNDERLINE_BAR,

    /** Reserved for pill background behind the first candidate. */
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
    val isLiquidGlass: Boolean = false,
    val sheetTopCornerRadiusDp: Float = 0f,
    val defaultShowKeyHints: Boolean = true,
    val blurRadiusDp: Float = 0f,
)

/**
 * Resolved color and surface tokens for one light/dark variant of a [KeyboardSkin].
 * All visual colors come from this structure so skins swap cleanly without modifying view logic.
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
    // Liquid Glass optical sheet, keycap gradients & specular rim tokens
    val glassSheetTop: Int = kb,
    val glassSheetBottom: Int = kb,
    val glassSheetBlurTop: Int = kb,
    val glassSheetBlurBottom: Int = kb,
    val glassSheetRimTop: Int = topBorder,
    val glassSheetRimBottom: Int = 0,
    val keyTopHighlight: Int = 0,
    val keyGradBottom: Int = key,
    val fnGradBottom: Int = fn,
    val btnGradTop: Int = btn,
    val btnGradBottom: Int = btn,
    val popupBg: Int = key,
    /** Outer backdrop color for floating panels inside the IME container (transparent in Liquid Glass). */
    val panelBg: Int = kb,
) {
    companion object {
        fun of(context: Context, skin: KeyboardSkin = KeyboardSkin.DEFAULT): Palette {
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return skin.resolve(isDark = night == Configuration.UI_MODE_NIGHT_YES)
        }

        /** Resolves the user-selected skin persisted in [FeelPrefs] (safe for runtime Services/Activities). */
        fun ofUserPref(context: Context): Palette {
            val skin = KeyboardSkin.byId(FeelPrefs.skinId(context))
            return of(context, skin)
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
        private val LIQUID_GLASS_STYLE = SkinStyle(
            keyCornerRadiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
            keyBorderWidthDp = 0.5f,
            keyShadowRadiusDp = 2f,
            keyShadowOffsetYDp = 0.75f,
            fnHasShadow = false,
            firstCandidateStyle = FirstCandidateStyle.UNDERLINE_BAR,
            isLiquidGlass = true,
            sheetTopCornerRadiusDp = 26f,
            defaultShowKeyHints = false,
            blurRadiusDp = 36f,
        )

        private val PAPER_STYLE = SkinStyle(
            keyCornerRadiusDp = FeelDimens.KEY_CORNER_RADIUS_DP,
            keyBorderWidthDp = FeelDimens.KEY_BORDER_WIDTH_DP,
            keyShadowRadiusDp = FeelDimens.KEY_SHADOW_RADIUS_DP,
            keyShadowOffsetYDp = FeelDimens.KEY_SHADOW_OFFSET_Y_DP,
            fnHasShadow = false,
            firstCandidateStyle = FirstCandidateStyle.UNDERLINE_BAR,
            isLiquidGlass = false,
            sheetTopCornerRadiusDp = 0f,
            defaultShowKeyHints = true,
            blurRadiusDp = 0f,
        )

        /** Flagship Silan Liquid Glass skin: floating curved frost, luminous glass keycaps, 5% Cobalt accent. */
        val LIQUID_GLASS = KeyboardSkin(
            id = KeyboardSkinId.LIQUID_GLASS,
            style = LIQUID_GLASS_STYLE,
            light = Palette(
                kb = 0xFFEDEFF4.toInt(),
                candBg = 0x00000000,
                preeditBg = 0x00000000,
                key = 0xF2FFFFFF.toInt(),
                fn = 0xC8FFFFFF.toInt(),
                fnInk = 0xFF1C1C20.toInt(),
                keyPressed = 0xFFE7F0FD.toInt(),
                fnPressed = 0xFFE2ECFC.toInt(),
                ink = 0xFF111113.toInt(),
                ink2 = 0xFF52525B.toInt(),
                hintInk = 0x8552525B.toInt(),
                btn = 0xFF2F5FA8.toInt(),
                btnInk = 0xFFFFFFFF.toInt(),
                accent = 0xFF2F5FA8.toInt(),
                keyBorder = 0x0A111113,
                fnBorder = 0x08111113,
                keyShadow = 0x14111113,
                topBorder = 0x00000000,
                candDivider = 0x0F111113,
                preeditDivider = 0x0A111113,
                candSep = 0x16111113,
                spaceDash = 0x28111113,
                popupShadow = 0x26111113,
                accentSoft = 0x1F2F5FA8,
                accentBorder = 0x452F5FA8,
                errorInk = 0xFFAB4235.toInt(),
                errorSoft = 0x17AB4235,
                errorBorder = 0x40AB4235,
                warnInk = 0xFF745002.toInt(),
                warnSoft = 0x1AC8963E,
                skeleton = 0xFFDCE0E8.toInt(),
                btnDisabled = 0xFFD2D6DF.toInt(),
                btnDisabledInk = 0xFF71717A.toInt(),
                style = LIQUID_GLASS_STYLE,
                isDark = false,
                successInk = 0xFF437746.toInt(),
                successSoft = 0x17437746,
                surfaceCanvas = 0xFFFFFFFF.toInt(),
                surfaceSubtle = 0xFFF4F6FA.toInt(),
                surfaceBorder = 0xFFE2E5EC.toInt(),
                chatUserBubble = 0xD9E4E8F0.toInt(),
                chatUserBorder = 0x17111113,
                glassSheetTop = 0xE6F2F4F8.toInt(),
                glassSheetBottom = 0xF0E8ECF3.toInt(),
                glassSheetBlurTop = 0x99F7F9FC.toInt(),
                glassSheetBlurBottom = 0xB3ECEFF5.toInt(),
                glassSheetRimTop = 0xEBFFFFFF.toInt(),
                glassSheetRimBottom = 0x00FFFFFF,
                keyTopHighlight = 0x00000000,
                keyGradBottom = 0xEBFFFFFF.toInt(),
                fnGradBottom = 0xBDFFFFFF.toInt(),
                btnGradTop = 0xFF366DC2.toInt(),
                btnGradBottom = 0xFF27559B.toInt(),
                popupBg = 0xFCFFFFFF.toInt(),
                panelBg = 0x00000000,
            ),
            dark = Palette(
                kb = 0xFF121215.toInt(),
                candBg = 0x00000000,
                preeditBg = 0x00000000,
                key = 0x2BFFFFFF,
                fn = 0x18FFFFFF,
                fnInk = 0xFFE4E4E7.toInt(),
                keyPressed = 0x4595B9F1,
                fnPressed = 0x3895B9F1,
                ink = 0xFFF4F4F5.toInt(),
                ink2 = 0xFFA1A1AA.toInt(),
                hintInk = 0x85A1A1AA.toInt(),
                btn = 0xFF4D84D8.toInt(),
                btnInk = 0xFFFFFFFF.toInt(),
                accent = 0xFF95B9F1.toInt(),
                keyBorder = 0x10FFFFFF,
                fnBorder = 0x0AFFFFFF,
                keyShadow = 0x26000000,
                topBorder = 0x00000000,
                candDivider = 0x16FFFFFF,
                preeditDivider = 0x10FFFFFF,
                candSep = 0x1EFFFFFF,
                spaceDash = 0x38FFFFFF,
                popupShadow = 0x73000000,
                accentSoft = 0x2995B9F1,
                accentBorder = 0x5295B9F1,
                errorInk = 0xFFEA998B.toInt(),
                errorSoft = 0x26EA998B,
                errorBorder = 0x4DEA998B,
                warnInk = 0xFFE2B66D.toInt(),
                warnSoft = 0x26E2B66D,
                skeleton = 0x33FFFFFF,
                btnDisabled = 0x29FFFFFF,
                btnDisabledInk = 0xFF71717A.toInt(),
                style = LIQUID_GLASS_STYLE,
                isDark = true,
                successInk = 0xFF9BC99B.toInt(),
                successSoft = 0x269BC99B,
                surfaceCanvas = 0xFF0E0E0F.toInt(),
                surfaceSubtle = 0xFF18181C.toInt(),
                surfaceBorder = 0xFF28282E.toInt(),
                chatUserBubble = 0x30FFFFFF,
                chatUserBorder = 0x1EFFFFFF,
                glassSheetTop = 0xEB18181D.toInt(),
                glassSheetBottom = 0xF5101014.toInt(),
                glassSheetBlurTop = 0xA316161B.toInt(),
                glassSheetBlurBottom = 0xBF0E0E12.toInt(),
                glassSheetRimTop = 0x38FFFFFF,
                glassSheetRimBottom = 0x00FFFFFF,
                keyTopHighlight = 0x00000000,
                keyGradBottom = 0x26FFFFFF,
                fnGradBottom = 0x14FFFFFF,
                btnGradTop = 0xFF5A91E8.toInt(),
                btnGradBottom = 0xFF396CC0.toInt(),
                popupBg = 0xF525252B.toInt(),
                panelBg = 0x00000000,
            ),
        )

        /** Classic opaque Direction A (素笺浮键). */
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

        val DEFAULT: KeyboardSkin = LIQUID_GLASS

        fun byId(id: KeyboardSkinId): KeyboardSkin = when (id) {
            KeyboardSkinId.LIQUID_GLASS -> LIQUID_GLASS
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
