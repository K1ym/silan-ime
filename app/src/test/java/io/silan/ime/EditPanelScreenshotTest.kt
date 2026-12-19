package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.edit.EditPanel
import io.silan.ime.edit.EditPanelUiState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class EditPanelSnapshotCase(val id: String) {
    NO_SELECTION("edit_panel_no_selection"),
    SELECTION_AI("edit_panel_selection_ai"),
    SELECTION("edit_panel_selection"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class EditPanelScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: EditPanelSnapshotCase,
) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = formFactor.deviceConfig(theme),
        theme = theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        val root = buildEditPanelRig(paparazzi.context, formFactor, snapshotCase)
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = listOf(
            // Phone light: edit panel with no selection
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, EditPanelSnapshotCase.NO_SELECTION),
            // Phone light: edit panel with a selection and the AI 改写 chip
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, EditPanelSnapshotCase.SELECTION_AI),
            // Phone dark: edit panel with a selection
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, EditPanelSnapshotCase.SELECTION),
            // Tablet split landscape: edit panel
            arrayOf(BoardFormFactor.TABLET_LANDSCAPE, BoardTheme.LIGHT, EditPanelSnapshotCase.SELECTION_AI),
        )
    }
}

private fun buildEditPanelRig(
    context: Context,
    formFactor: BoardFormFactor,
    snapshotCase: EditPanelSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val spec = resolveKeyboardLayoutSpec(
        smallestScreenWidthDp = formFactor.smallestWidthDp,
        isLandscape = formFactor.isLandscape,
    )
    val screenWidthPx = (formFactor.widthDp * density).toInt()
    val topOverflowPx = (FeelDimens.PREVIEW_TOP_OVERFLOW_DP * density).toInt()
    val topBorderPx = (FeelDimens.KEYBOARD_TOP_BORDER_DP * density).toInt().coerceAtLeast(1)
    val bottomPadPx = (spec.bottomPadDp * density).toInt()

    val uiState = when (snapshotCase) {
        EditPanelSnapshotCase.NO_SELECTION -> EditPanelUiState(
            hasSelection = false,
            selectedCharCount = 0,
            selectionMode = false,
            showAiRewriteChip = false,
        )
        EditPanelSnapshotCase.SELECTION_AI -> EditPanelUiState(
            hasSelection = true,
            selectedCharCount = 10,
            selectionMode = true,
            showAiRewriteChip = true,
        )
        EditPanelSnapshotCase.SELECTION -> EditPanelUiState(
            hasSelection = true,
            selectedCharCount = 10,
            selectionMode = true,
            showAiRewriteChip = true,
        )
    }

    val panel = EditPanel(
        context = context,
        palette = palette,
    ).apply {
        layoutSpec = spec
        render(uiState)
    }

    val topBorder = View(context).apply {
        setBackgroundColor(palette.topBorder)
    }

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
