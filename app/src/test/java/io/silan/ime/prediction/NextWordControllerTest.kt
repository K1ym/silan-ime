package io.silan.ime.prediction

import android.text.InputType
import io.silan.ime.ai.EditorSensitivity
import io.silan.ime.ai.EditorSignal
import io.silan.ime.ai.SecretCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NextWordControllerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val normalEditor = EditorSignal(
        inputType = InputType.TYPE_CLASS_TEXT,
        packageName = "com.example.notes",
    )

    private fun createController(
        seed: Map<String, List<String>> = mapOf(
            "谢谢" to listOf("大家", "你", "邀请"),
            "你" to listOf("的", "们", "好"),
            "大家" to listOf("好", "都"),
        ),
        states: MutableList<NextWordBarState> = mutableListOf(),
    ): Pair<NextWordController, EncryptedNextWordStore> {
        val store = EncryptedNextWordStore(
            file = File(tempFolder.root, "ctrl-${System.nanoTime()}.enc"),
            cipher = PassThroughCipher(),
            seedTableProvider = { NextWordSeedTable.fromMap(seed) },
        )
        val controller = NextWordController(
            store = store,
            onStateChanged = { states.add(it) },
        )
        controller.onEditorChanged(normalEditor)
        return controller to store
    }

    @Test
    fun showsSuggestionsAfterCommitAndChainsOnTap() {
        val (controller, store) = createController()
        val committed = mutableListOf<String>()

        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        assertEquals("谢谢", controller.state.anchorWord)
        assertEquals(listOf("大家", "你", "邀请"), controller.state.suggestions)

        // Tapping "你" commits it, learns ("谢谢" -> "你"), and advances to next round for "你".
        val tapped = controller.onSuggestionTapped(1) { word ->
            committed.add(word)
            true
        }
        assertEquals("你", tapped)
        assertEquals(listOf("你"), committed)
        assertEquals("你", controller.state.anchorWord)
        assertEquals(listOf("的", "们", "好"), controller.state.suggestions)
        assertEquals(1, store.learnedPairCount())
        // Learned pair ("谢谢" -> "你") now ranks first for "谢谢".
        assertEquals("你", store.suggest("谢谢").first())
    }

    @Test
    fun composingLetterClearsBarButPreservesBigramChainForNextCommit() {
        val (controller, store) = createController()

        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)

        // Starting to type pinyin clears the suggestion bar immediately.
        controller.onComposingStarted()
        assertFalse(controller.state.isVisible)

        // Committing the next Chinese word learns ("谢谢" -> "老板").
        controller.onChineseWordCommitted("老板")
        assertEquals(1, store.learnedPairCount())
        assertEquals("老板", store.suggest("谢谢").first())
    }

    @Test
    fun clearsOnSpaceDirectLetterDeleteCursorMoveSelectionAndFieldSwitch() {
        val (controller, store) = createController()

        // 1. Space / direct letter clears and breaks bigram chain.
        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onDirectInputOrSpace()
        assertFalse(controller.state.isVisible)
        controller.onChineseWordCommitted("老板")
        assertEquals(0, store.learnedPairCount())

        // 2. Delete clears and breaks chain.
        controller.onEditorChanged(normalEditor)
        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onDelete()
        assertFalse(controller.state.isVisible)
        controller.onChineseWordCommitted("老板")
        assertEquals(0, store.learnedPairCount())

        // 3. Explicit cursor movement clears.
        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onCursorMoved()
        assertFalse(controller.state.isVisible)

        // 4. First onUpdateSelection echo from our own commit keeps suggestions; subsequent cursor move clears.
        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onSelectionChanged(oldSelStart = 0, oldSelEnd = 0, newSelStart = 2, newSelEnd = 2)
        assertTrue(controller.state.isVisible)
        // Stationary echo does not clear.
        controller.onSelectionChanged(oldSelStart = 2, oldSelEnd = 2, newSelStart = 2, newSelEnd = 2)
        assertTrue(controller.state.isVisible)
        // User moves cursor -> clears.
        controller.onSelectionChanged(oldSelStart = 2, oldSelEnd = 2, newSelStart = 1, newSelEnd = 1)
        assertFalse(controller.state.isVisible)

        // 5. Text range selection clears immediately even on first callback.
        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onSelectionChanged(oldSelStart = 2, oldSelEnd = 2, newSelStart = 0, newSelEnd = 2)
        assertFalse(controller.state.isVisible)

        // 6. Switching fields clears.
        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onEditorChanged(normalEditor.copy(packageName = "com.example.other"))
        assertFalse(controller.state.isVisible)

        // 7. Suppression (e.g. AI completion / panel) and input-view finish clear.
        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onSuppressed()
        assertFalse(controller.state.isVisible)

        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)
        controller.onInputViewFinished()
        assertFalse(controller.state.isVisible)
    }

    @Test
    fun sensitiveEditorsNeverRecordBigrams() {
        val (controller, store) = createController()

        val sensitiveEditors = listOf(
            EditorSignal(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = EditorSensitivity.FLAG_NO_PERSONALIZED_LEARNING,
            ),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                packageName = "com.x8bit.bitwarden",
            ),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                packageName = "com.eg.android.alipaygphone",
            ),
            EditorSignal(
                inputType = InputType.TYPE_CLASS_TEXT,
                hintText = "请输入验证码",
            ),
            null,
        )

        for (signal in sensitiveEditors) {
            controller.onEditorChanged(signal)
            controller.onChineseWordCommitted("谢谢")
            controller.onChineseWordCommitted("老板")
        }

        assertEquals(0, store.learnedPairCount())
    }

    @Test
    fun removeSuggestionDropsPairAndRefreshesBar() {
        val (controller, _) = createController()

        controller.onChineseWordCommitted("谢谢")
        assertEquals(listOf("大家", "你", "邀请"), controller.state.suggestions)

        assertTrue(controller.removeSuggestion(0))
        assertEquals(listOf("你", "邀请"), controller.state.suggestions)

        assertTrue(controller.removeSuggestion(0))
        assertEquals(listOf("邀请"), controller.state.suggestions)

        assertTrue(controller.removeSuggestion(0))
        assertFalse(controller.state.isVisible)
        assertNull(controller.state.anchorWord)
    }

    @Test
    fun nonChineseCommitClearsSuggestionsAndBreaksChain() {
        val (controller, store) = createController()

        controller.onChineseWordCommitted("谢谢")
        assertTrue(controller.state.isVisible)

        controller.onChineseWordCommitted("，")
        assertFalse(controller.state.isVisible)

        controller.onChineseWordCommitted("老板")
        assertEquals(0, store.learnedPairCount())
    }

    private class PassThroughCipher : SecretCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = ByteArray(28 + plaintext.size).also { out ->
            System.arraycopy(plaintext, 0, out, 28, plaintext.size)
        }

        override fun decrypt(envelope: ByteArray): ByteArray =
            envelope.copyOfRange(28, envelope.size)

        override fun resetKey() = Unit
    }
}
