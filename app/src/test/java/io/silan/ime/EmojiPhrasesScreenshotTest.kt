package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.android.resources.Density
import com.android.resources.NightMode
import com.android.resources.ScreenOrientation
import io.silan.ime.emoji.EmojiCatalog
import io.silan.ime.emoji.EmojiCategory
import io.silan.ime.emoji.EmojiPanel
import io.silan.ime.emoji.EmojiPanelUiState
import io.silan.ime.phrases.QuickPhraseEntry
import io.silan.ime.phrases.QuickPhrasePanel
import io.silan.ime.phrases.QuickPhrasePanelUiState
import io.silan.ime.voice.VoicePhase
import io.silan.ime.voice.VoiceUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class EmojiPhrasesDevice(
    val id: String,
    val widthDp: Int,
    val heightDp: Int,
    val smallestWidthDp: Int,
    val isLandscape: Boolean,
) {
    PHONE_360("phone_360_portrait", 360, 800, 360, false),
    PHONE_412("phone_portrait", 412, 915, 412, false),
    TABLET_LANDSCAPE("tablet_landscape", 1280, 800, 800, true),
    ;

    fun deviceConfig(theme: BoardTheme): DeviceConfig {
        val density = Density.XHIGH
        val scale = density.dpiValue / 160
        return DeviceConfig.PIXEL_6.copy(
            screenWidth = widthDp * scale,
            screenHeight = heightDp * scale,
            xdpi = density.dpiValue,
            ydpi = density.dpiValue,
            density = density,
            orientation = if (isLandscape) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT,
            nightMode = if (theme == BoardTheme.DARK) NightMode.NIGHT else NightMode.NOTNIGHT,
        )
    }

    override fun toString(): String = id
}

enum class EmojiPhrasesSnapshotCase(val id: String) {
    EMOJI_SMILEYS("emoji_panel"),
    EMOJI_RECENT("emoji_recent"),
    PHRASES_ITEMS("quick_phrases_items"),
    PHRASES_EMPTY("quick_phrases_empty"),
    IDLE_TOOLBAR_5("idle_toolbar_5"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class EmojiPhrasesScreenshotTest(
    private val device: EmojiPhrasesDevice,
    private val theme: BoardTheme,
    private val snapshotCase: EmojiPhrasesSnapshotCase,
) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = device.deviceConfig(theme),
        theme = theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        val root = when (snapshotCase) {
            EmojiPhrasesSnapshotCase.EMOJI_SMILEYS,
            EmojiPhrasesSnapshotCase.EMOJI_RECENT,
            -> buildEmojiPanelRig(paparazzi.context, device, snapshotCase)

            EmojiPhrasesSnapshotCase.PHRASES_ITEMS,
            EmojiPhrasesSnapshotCase.PHRASES_EMPTY,
            -> buildQuickPhrasePanelRig(paparazzi.context, device, snapshotCase)

            EmojiPhrasesSnapshotCase.IDLE_TOOLBAR_5 ->
                buildFiveIconToolbarRig(paparazzi.context, device)
        }
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = listOf(
            // Emoji panel: phone light and dark
            arrayOf(EmojiPhrasesDevice.PHONE_412, BoardTheme.LIGHT, EmojiPhrasesSnapshotCase.EMOJI_SMILEYS),
            arrayOf(EmojiPhrasesDevice.PHONE_412, BoardTheme.DARK, EmojiPhrasesSnapshotCase.EMOJI_SMILEYS),
            // Emoji 最近 tab
            arrayOf(EmojiPhrasesDevice.PHONE_412, BoardTheme.LIGHT, EmojiPhrasesSnapshotCase.EMOJI_RECENT),
            // Quick phrases with items (light + dark) and empty
            arrayOf(EmojiPhrasesDevice.PHONE_412, BoardTheme.LIGHT, EmojiPhrasesSnapshotCase.PHRASES_ITEMS),
            arrayOf(EmojiPhrasesDevice.PHONE_412, BoardTheme.DARK, EmojiPhrasesSnapshotCase.PHRASES_ITEMS),
            arrayOf(EmojiPhrasesDevice.PHONE_412, BoardTheme.LIGHT, EmojiPhrasesSnapshotCase.PHRASES_EMPTY),
            // Tablet split emoji panel
            arrayOf(EmojiPhrasesDevice.TABLET_LANDSCAPE, BoardTheme.LIGHT, EmojiPhrasesSnapshotCase.EMOJI_SMILEYS),
            // Idle toolbar with all 5 icons at 360dp and 412dp
            arrayOf(EmojiPhrasesDevice.PHONE_360, BoardTheme.LIGHT, EmojiPhrasesSnapshotCase.IDLE_TOOLBAR_5),
            arrayOf(EmojiPhrasesDevice.PHONE_412, BoardTheme.LIGHT, EmojiPhrasesSnapshotCase.IDLE_TOOLBAR_5),
        )
    }
}

private fun sampleEmojiCatalog(context: Context): EmojiCatalog {
    val fromAssets = runCatching {
        context.assets.open("rime/silan_emoji.tsv").use { EmojiCatalog.parse(it) }
    }.getOrNull()
    if (fromAssets != null && !fromAssets.isEmpty) return fromAssets
    return EmojiCatalog.fromGroups(
        mapOf(
            EmojiCategory.SMILEYS to listOf(
                "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😂",
                "🙂", "🙃", "😉", "😊", "😇", "🥰", "😍", "🤩",
                "😘", "😗", "😚", "😙", "😋", "😛", "😜", "🤪",
                "😝", "🤗", "🤭", "🤫", "🤔", "🤐", "🤨", "😐",
            ),
        ),
    )
}

private fun buildEmojiPanelRig(
    context: Context,
    device: EmojiPhrasesDevice,
    snapshotCase: EmojiPhrasesSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = device.smallestWidthDp,
        isLandscape = device.isLandscape,
    )
    val screenWidthPx = (device.widthDp * density).toInt()
    val topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
    val topBorderPx = (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1)
    val bottomPadPx = (spec.bottomPadDp * density).toInt()

    val catalog = sampleEmojiCatalog(context)
    val recents = listOf("😂", "❤️", "👍", "🙏", "🎉", "🔥", "😊", "✨", "🤔", "👏", "🚀", "☕")
    val uiState = when (snapshotCase) {
        EmojiPhrasesSnapshotCase.EMOJI_RECENT -> EmojiPanelUiState(
            catalog = catalog,
            recents = recents,
            selectedCategory = EmojiCategory.RECENT,
        )
        else -> EmojiPanelUiState(
            catalog = catalog,
            recents = recents,
            selectedCategory = EmojiCategory.SMILEYS,
        )
    }

    val panel = EmojiPanel(
        context = context,
        palette = palette,
    ).apply {
        layoutSpec = spec
        render(uiState, resetScroll = true)
    }

    val topBorder = View(context).apply { setBackgroundColor(palette.topBorder) }
    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        applyScreenshotSheetChrome(this, topBorder, palette, density, bottomPadPx)
        addView(topBorder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, topBorderPx))
        addView(panel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    return FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            column,
            FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = topOverflowPx
            },
        )
    }
}

private fun buildQuickPhrasePanelRig(
    context: Context,
    device: EmojiPhrasesDevice,
    snapshotCase: EmojiPhrasesSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = device.smallestWidthDp,
        isLandscape = device.isLandscape,
    )
    val screenWidthPx = (device.widthDp * density).toInt()
    val topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
    val topBorderPx = (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1)
    val bottomPadPx = (spec.bottomPadDp * density).toInt()

    val uiState = when (snapshotCase) {
        EmojiPhrasesSnapshotCase.PHRASES_EMPTY -> QuickPhrasePanelUiState()
        else -> QuickPhrasePanelUiState(
            entries = listOf(
                QuickPhraseEntry(
                    id = "q1",
                    text = "北京市朝阳区建国路 89 号院 12 号楼 1402，林舟，138-0013-8000",
                    createdAtMs = 1_000L,
                ),
                QuickPhraseEntry(
                    id = "q2",
                    text = "linzhou@silan.app",
                    createdAtMs = 2_000L,
                ),
                QuickPhraseEntry(
                    id = "q3",
                    text = "好的收到，我稍后处理完发你。",
                    createdAtMs = 3_000L,
                ),
            ),
        )
    }

    val panel = QuickPhrasePanel(
        context = context,
        palette = palette,
    ).apply {
        layoutSpec = spec
        render(uiState, resetScroll = true)
    }

    val topBorder = View(context).apply { setBackgroundColor(palette.topBorder) }
    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        applyScreenshotSheetChrome(this, topBorder, palette, density, bottomPadPx)
        addView(topBorder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, topBorderPx))
        addView(panel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    return FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            column,
            FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = topOverflowPx
            },
        )
    }
}

private fun buildFiveIconToolbarRig(
    context: Context,
    device: EmojiPhrasesDevice,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = device.smallestWidthDp,
        isLandscape = device.isLandscape,
    )
    val screenWidthPx = (device.widthDp * density).toInt()
    val topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
    val topBorderPx = (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1)
    val bottomPadPx = (spec.bottomPadDp * density).toInt()

    val bar = CandidateBar(
        context = context,
        palette = palette,
        onPick = {},
        onExpand = {},
        onMark = {},
    ).apply {
        isSplitLayout = spec.split != null
        maxWidthDp = spec.maxWidthDp
        candidateRowHeightDp = spec.candidateBarHeightDp
        show(emptyArray())
        setStatus("")
        setVoiceUiState(VoiceUiState(micVisible = true, willPolish = true, phase = VoicePhase.Idle))
        setIdleToolbarState(
            IdleToolbarState.Visible(
                items = IdleToolbarItem.DEFAULT_ITEMS,
                expanded = true,
            ),
        )
    }

    val keyboard = KeyboardView(
        context = context,
        palette = palette,
        feedback = null,
        perf = PerfTracker(enabled = false),
        onKey = {},
    ).apply {
        layoutSpec = spec
        zhMode = true
        rows = Layouts.letters(zh = true, returnLabel = "发送")
    }

    val topBorder = View(context).apply { setBackgroundColor(palette.topBorder) }
    val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        applyScreenshotSheetChrome(this, topBorder, palette, density, bottomPadPx)
        addView(topBorder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, topBorderPx))
        addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(keyboard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    return FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            column,
            FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = topOverflowPx
            },
        )
    }
}
