package io.silan.ime.prediction

import io.silan.ime.rime.RimeCandidateApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateDeleteControllerTest {

    private class FakeRimeCandidateApi(
        override var isReady: Boolean = true,
        private var currentPreedit: String = "ni hao",
        initialCandidates: List<String> = listOf("你好", "拟好", "尼好"),
        private val removeOnDelete: Boolean = true,
    ) : RimeCandidateApi {
        val items = initialCandidates.toMutableList()
        val deletedIndices = mutableListOf<Int>()

        override fun candidates(): Array<String> = items.toTypedArray()
        override fun preedit(): String = currentPreedit
        override fun selectCandidate(index: Int): Boolean = index in items.indices
        override fun changePage(backward: Boolean): Boolean = false

        override fun deleteCandidate(index: Int): Boolean {
            if (!isReady || index !in items.indices) return false
            deletedIndices.add(index)
            if (removeOnDelete) {
                items.removeAt(index)
                if (items.isEmpty()) currentPreedit = ""
            }
            return true
        }
    }

    private class FakeNoticeScheduler : CandidateNoticeScheduler {
        data class Scheduled(val delayMs: Long, val action: Runnable)
        val pending = mutableListOf<Scheduled>()

        override fun postDelayed(delayMs: Long, action: () -> Unit): Runnable {
            val r = Runnable(action)
            pending.add(Scheduled(delayMs, r))
            return r
        }

        override fun cancel(token: Runnable) {
            pending.removeAll { it.action === token }
        }

        fun runAll() {
            val copy = pending.toList()
            pending.clear()
            copy.forEach { it.action.run() }
        }
    }

    @Test
    fun longPressAndConfirmDeletesRimeCandidateRefreshesAndShowsNotice() {
        val rime = FakeRimeCandidateApi(initialCandidates = listOf("你好", "拟好", "尼好"))
        val scheduler = FakeNoticeScheduler()
        val popupEvents = mutableListOf<PendingCandidateDelete?>()
        val noticeEvents = mutableListOf<String?>()
        var refreshedCandidates: List<String> = emptyList()
        var refreshedPreedit = ""

        val controller = CandidateDeleteController(
            rimeApi = rime,
            onDeleteNextWord = { false },
            scheduler = scheduler,
            onPopupChanged = { popupEvents.add(it) },
            onNoticeChanged = { noticeEvents.add(it) },
            onRimeRefreshed = { cands, preedit ->
                refreshedCandidates = cands.toList()
                refreshedPreedit = preedit
            },
        )

        controller.openPopup(CandidateDeleteSource.RIME_COMPOSING, index = 1, label = "拟好")
        assertEquals(PendingCandidateDelete(CandidateDeleteSource.RIME_COMPOSING, 1, "拟好"), controller.pendingDelete)
        assertEquals(1, popupEvents.size)

        assertTrue(controller.confirmDelete())
        assertNull(controller.pendingDelete)
        assertEquals(listOf(1), rime.deletedIndices)
        assertEquals(listOf("你好", "尼好"), refreshedCandidates)
        assertEquals("ni hao", refreshedPreedit)
        assertEquals(CandidateDeleteController.NOTICE_DEPRIORITIZED, controller.activeNotice)
        assertEquals(listOf("已不再优先"), noticeEvents)
        assertEquals(CandidateDeleteController.NOTICE_TIMEOUT_MS, scheduler.pending.single().delayMs)

        // Notice auto-clears when the timeout fires.
        scheduler.runAll()
        assertNull(controller.activeNotice)
        assertEquals(listOf("已不再优先", null), noticeEvents)
    }

    @Test
    fun systemDictionaryWordResetStillRefreshesAndShowsNotice() {
        val rime = FakeRimeCandidateApi(
            initialCandidates = listOf("你好", "拟好"),
            removeOnDelete = false, // Simulates system dictionary word whose learned frequency is reset.
        )
        val scheduler = FakeNoticeScheduler()
        var refreshCount = 0
        val controller = CandidateDeleteController(
            rimeApi = rime,
            onDeleteNextWord = { false },
            scheduler = scheduler,
            onRimeRefreshed = { _, _ -> refreshCount++ },
        )

        controller.openPopup(CandidateDeleteSource.RIME_COMPOSING, index = 0, label = "你好")
        assertTrue(controller.confirmDelete())
        assertEquals(listOf(0), rime.deletedIndices)
        assertEquals(1, refreshCount)
        assertEquals("已不再优先", controller.activeNotice)
    }

    @Test
    fun dismissCancelsPopupWithoutCallingRime() {
        val rime = FakeRimeCandidateApi()
        val scheduler = FakeNoticeScheduler()
        val controller = CandidateDeleteController(
            rimeApi = rime,
            onDeleteNextWord = { false },
            scheduler = scheduler,
        )

        controller.openPopup(CandidateDeleteSource.RIME_COMPOSING, index = 0, label = "你好")
        controller.dismissPopup()
        assertNull(controller.pendingDelete)
        assertFalse(controller.confirmDelete())
        assertTrue(rime.deletedIndices.isEmpty())
        assertNull(controller.activeNotice)
    }

    @Test
    fun notReadyOrOutOfRangeRimeDeleteDoesNotShowNotice() {
        val rime = FakeRimeCandidateApi(isReady = false)
        val scheduler = FakeNoticeScheduler()
        val controller = CandidateDeleteController(
            rimeApi = rime,
            onDeleteNextWord = { false },
            scheduler = scheduler,
        )

        controller.openPopup(CandidateDeleteSource.RIME_COMPOSING, index = 0, label = "你好")
        assertFalse(controller.confirmDelete())
        assertNull(controller.activeNotice)

        rime.isReady = true
        controller.openPopup(CandidateDeleteSource.RIME_COMPOSING, index = 99, label = "越界")
        assertFalse(controller.confirmDelete())
        assertNull(controller.activeNotice)
    }

    @Test
    fun longPressNextWordSuggestionRemovesPairFromLocalModel() {
        val rime = FakeRimeCandidateApi()
        val scheduler = FakeNoticeScheduler()
        val removedNextWordIndices = mutableListOf<Int>()
        val controller = CandidateDeleteController(
            rimeApi = rime,
            onDeleteNextWord = { idx ->
                removedNextWordIndices.add(idx)
                true
            },
            scheduler = scheduler,
        )

        controller.openPopup(CandidateDeleteSource.NEXT_WORD_SUGGESTION, index = 2, label = "邀请")
        assertTrue(controller.confirmDelete())
        assertEquals(listOf(2), removedNextWordIndices)
        assertTrue(rime.deletedIndices.isEmpty())
        assertNull(controller.pendingDelete)
    }
}
