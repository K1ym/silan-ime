package io.silan.ime

import android.view.View
import android.widget.LinearLayout
import io.silan.ime.ai.AskSilanPanel
import io.silan.ime.ai.RewritePreviewPanel
import io.silan.ime.clipboard.ClipboardPanel
import io.silan.ime.edit.EditPanel
import io.silan.ime.emoji.EmojiPanel
import io.silan.ime.phrases.QuickPhrasePanel
import io.silan.ime.telemetry.TelemetryStore

/** Active bottom-area surface resolved in strict precedence order. */
enum class ActiveImeSurface {
    KEYBOARD,
    CANDIDATE_GRID,
    ASK_SILAN,
    REWRITE,
    CLIPBOARD,
    EDIT,
    EMOJI,
    QUICK_PHRASE,
}

/** Pure surface-visibility decision shared by [ImePanelHost] and JVM unit tests. */
data class SurfaceVisibilityDecision(
    val activeSurface: ActiveImeSurface,
    val showCandidateBar: Boolean,
    val showKeyboard: Boolean,
)

object SurfaceVisibilityResolver {
    fun resolve(
        gridExpanded: Boolean,
        askPanelVisible: Boolean,
        rewritePanelVisible: Boolean,
        clipboardPanelOpen: Boolean,
        editPanelOpen: Boolean,
        emojiPanelOpen: Boolean,
        quickPhrasePanelOpen: Boolean,
    ): SurfaceVisibilityDecision {
        val active = when {
            gridExpanded -> ActiveImeSurface.CANDIDATE_GRID
            askPanelVisible -> ActiveImeSurface.ASK_SILAN
            rewritePanelVisible -> ActiveImeSurface.REWRITE
            clipboardPanelOpen -> ActiveImeSurface.CLIPBOARD
            editPanelOpen -> ActiveImeSurface.EDIT
            emojiPanelOpen -> ActiveImeSurface.EMOJI
            quickPhrasePanelOpen -> ActiveImeSurface.QUICK_PHRASE
            else -> ActiveImeSurface.KEYBOARD
        }
        val hideBase = active != ActiveImeSurface.KEYBOARD && active != ActiveImeSurface.REWRITE
        return SurfaceVisibilityDecision(
            activeSurface = active,
            showCandidateBar = !hideBase,
            showKeyboard = active == ActiveImeSurface.KEYBOARD,
        )
    }
}

/**
 * Lazy overlay panel host for [SilanImeService].
 *
 * Defers inflation and view attachment of the 7 secondary overlay panels until each panel is first
 * opened, keeping `onCreateInputView()` fast and memory-light for regular typing sessions.
 */
internal class ImePanelHost(
    private val container: LinearLayout,
    initialSpec: KeyboardLayoutSpec,
    private val telemetry: TelemetryStore?,
    private val createRewritePanel: (KeyboardLayoutSpec) -> RewritePreviewPanel,
    private val createAskSilanPanel: (KeyboardLayoutSpec) -> AskSilanPanel,
    private val createClipboardPanel: (KeyboardLayoutSpec) -> ClipboardPanel,
    private val createEditPanel: (KeyboardLayoutSpec) -> EditPanel,
    private val createEmojiPanel: (KeyboardLayoutSpec) -> EmojiPanel,
    private val createQuickPhrasePanel: (KeyboardLayoutSpec) -> QuickPhrasePanel,
    private val createCandidateGrid: (KeyboardLayoutSpec) -> CandidateGridView,
) {
    private var currentSpec: KeyboardLayoutSpec = initialSpec

    var rewritePanelIfCreated: RewritePreviewPanel? = null
        private set
    var askSilanPanelIfCreated: AskSilanPanel? = null
        private set
    var clipboardPanelIfCreated: ClipboardPanel? = null
        private set
    var editPanelIfCreated: EditPanel? = null
        private set
    var emojiPanelIfCreated: EmojiPanel? = null
        private set
    var quickPhrasePanelIfCreated: QuickPhrasePanel? = null
        private set
    var candidateGridIfCreated: CandidateGridView? = null
        private set

    fun rewritePanel(): RewritePreviewPanel =
        rewritePanelIfCreated ?: attachMeasured { createRewritePanel(currentSpec) }.also {
            rewritePanelIfCreated = it
        }

    fun askSilanPanel(): AskSilanPanel =
        askSilanPanelIfCreated ?: attachMeasured { createAskSilanPanel(currentSpec) }.also {
            askSilanPanelIfCreated = it
        }

    fun clipboardPanel(): ClipboardPanel =
        clipboardPanelIfCreated ?: attachMeasured { createClipboardPanel(currentSpec) }.also {
            clipboardPanelIfCreated = it
        }

    fun editPanel(): EditPanel =
        editPanelIfCreated ?: attachMeasured { createEditPanel(currentSpec) }.also {
            editPanelIfCreated = it
        }

    fun emojiPanel(): EmojiPanel =
        emojiPanelIfCreated ?: attachMeasured { createEmojiPanel(currentSpec) }.also {
            emojiPanelIfCreated = it
        }

    fun quickPhrasePanel(): QuickPhrasePanel =
        quickPhrasePanelIfCreated ?: attachMeasured { createQuickPhrasePanel(currentSpec) }.also {
            quickPhrasePanelIfCreated = it
        }

    fun candidateGrid(): CandidateGridView =
        candidateGridIfCreated ?: attachMeasured { createCandidateGrid(currentSpec) }.also {
            candidateGridIfCreated = it
        }

    fun applyLayoutSpec(spec: KeyboardLayoutSpec) {
        currentSpec = spec
        rewritePanelIfCreated?.layoutSpec = spec
        askSilanPanelIfCreated?.layoutSpec = spec
        clipboardPanelIfCreated?.layoutSpec = spec
        editPanelIfCreated?.layoutSpec = spec
        emojiPanelIfCreated?.layoutSpec = spec
        quickPhrasePanelIfCreated?.layoutSpec = spec
        candidateGridIfCreated?.layoutSpec = spec
    }

    fun applySplitSideMarginSpec(spec: KeyboardLayoutSpec) {
        currentSpec = spec
        clipboardPanelIfCreated?.layoutSpec = spec
        editPanelIfCreated?.layoutSpec = spec
        emojiPanelIfCreated?.layoutSpec = spec
        quickPhrasePanelIfCreated?.layoutSpec = spec
    }

    fun applyVisibility(
        decision: SurfaceVisibilityDecision,
        bar: CandidateBar?,
        keyboard: KeyboardView?,
    ) {
        bar?.visibility = if (decision.showCandidateBar) View.VISIBLE else View.GONE
        keyboard?.visibility = if (decision.showKeyboard) View.VISIBLE else View.GONE

        setPanelVisibility(askSilanPanelIfCreated, decision.activeSurface == ActiveImeSurface.ASK_SILAN)
        setPanelVisibility(rewritePanelIfCreated, decision.activeSurface == ActiveImeSurface.REWRITE)
        setPanelVisibility(clipboardPanelIfCreated, decision.activeSurface == ActiveImeSurface.CLIPBOARD)
        setPanelVisibility(editPanelIfCreated, decision.activeSurface == ActiveImeSurface.EDIT)
        setPanelVisibility(emojiPanelIfCreated, decision.activeSurface == ActiveImeSurface.EMOJI)
        setPanelVisibility(quickPhrasePanelIfCreated, decision.activeSurface == ActiveImeSurface.QUICK_PHRASE)
        setPanelVisibility(candidateGridIfCreated, decision.activeSurface == ActiveImeSurface.CANDIDATE_GRID)
    }

    private fun setPanelVisibility(panel: View?, visible: Boolean) {
        if (panel == null) return
        val next = if (visible) View.VISIBLE else View.GONE
        if (panel.visibility != next) {
            panel.visibility = next
        }
    }

    private inline fun <T : View> attachMeasured(factory: () -> T): T {
        val startNs = System.nanoTime()
        val view = factory()
        view.visibility = View.GONE
        container.addView(
            view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        telemetry?.recordPanelOpenNanos(System.nanoTime() - startNs)
        return view
    }
}
