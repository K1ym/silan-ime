package io.silan.ime.clipboard

import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class EncryptedClipboardStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(
        file: File = File(tempFolder.root, "clipboard.enc"),
        cipher: SecretCipher = JvmAesGcmCipher(),
        enabled: AtomicBoolean = AtomicBoolean(true),
        nowMs: AtomicLong = AtomicLong(1_000_000L),
        seq: AtomicInteger = AtomicInteger(0),
    ): EncryptedClipboardStore = EncryptedClipboardStore(
        file = file,
        cipher = cipher,
        isEnabled = { enabled.get() },
        clockMs = { nowMs.get() },
        idGenerator = { "clip-${seq.incrementAndGet()}" },
    )

    @Test
    fun evictionKeeps30MostRecentUnpinnedAndNeverEvictsPinnedOrExpiresByTime() {
        val now = AtomicLong(1_000L)
        val file = File(tempFolder.root, "eviction.enc")
        val cipher = JvmAesGcmCipher()
        val store = newStore(file = file, cipher = cipher, nowMs = now)

        val pinned1 = store.record("pinned-old-1", copiedAtMs = now.getAndAdd(1000L))!!
        val pinned2 = store.record("pinned-old-2", copiedAtMs = now.getAndAdd(1000L))!!
        assertTrue(store.setPinned(pinned1.id, true))
        assertTrue(store.setPinned(pinned2.id, true))

        // Add 35 unpinned entries spread over a full year to verify no time-based expiry either.
        for (i in 1..35) {
            now.addAndGet(10L * 24L * 60L * 60L * 1_000L)
            store.record("recent-$i", copiedAtMs = now.get())
        }

        val pinned = store.pinnedEntries()
        val recent = store.recentEntries()
        assertEquals(listOf("pinned-old-2", "pinned-old-1"), pinned.map { it.text })
        assertEquals(EncryptedClipboardStore.MAX_UNPINNED, recent.size)
        assertEquals("recent-35", recent.first().text)
        assertEquals("recent-6", recent.last().text)
        assertFalse(recent.any { it.text == "recent-1" || it.text == "recent-5" })

        // Reloading from encrypted disk preserves exact pinned + 30 recent items with no plaintext on disk.
        val rawDisk = file.readText(StandardCharsets.UTF_8)
        assertFalse(rawDisk.contains("pinned-old-1"))
        assertFalse(rawDisk.contains("recent-35"))
        assertTrue(rawDisk.lines().filter { it.isNotBlank() }.all { it.startsWith(SecretStore.ENVELOPE_PREFIX) })

        val reloaded = newStore(file = file, cipher = cipher, nowMs = now)
        assertEquals(listOf("pinned-old-2", "pinned-old-1"), reloaded.pinnedEntries().map { it.text })
        assertEquals(30, reloaded.recentEntries().size)
        assertEquals("recent-35", reloaded.recentEntries().first().text)
        assertEquals("recent-6", reloaded.recentEntries().last().text)
    }

    @Test
    fun dedupeMovesExistingToTopPreservingPinAndResyncDoesNotChurn() {
        val now = AtomicLong(10_000L)
        val store = newStore(nowMs = now)

        val first = store.record("alpha", copiedAtMs = 10_000L, hasExplicitTimestamp = true)!!
        store.record("beta", copiedAtMs = 20_000L, hasExplicitTimestamp = true)
        assertTrue(store.setPinned(first.id, true))

        // Resync with same timestamp must not churn id or copiedAtMs.
        assertNull(
            store.record(
                "alpha",
                copiedAtMs = 10_000L,
                isResync = true,
                hasExplicitTimestamp = true,
            ),
        )
        assertEquals(first.id, store.pinnedEntries().single().id)
        assertEquals(10_000L, store.pinnedEntries().single().copiedAtMs)

        // Genuine re-copy moves text to top with new id and timestamp while keeping pinned=true.
        val recopied = store.record("  alpha  ", copiedAtMs = 30_000L, hasExplicitTimestamp = true)!!
        assertNotEquals(first.id, recopied.id)
        assertTrue(recopied.pinned)
        assertEquals(30_000L, recopied.copiedAtMs)
        assertEquals(2, store.totalCount())
        assertEquals(recopied.id, store.newestEntry()?.id)

        // Dedupe on unpinned moves it to top of recent.
        store.record("gamma", copiedAtMs = 40_000L)
        val betaAgain = store.record("beta", copiedAtMs = 50_000L)!!
        assertEquals(listOf("beta", "gamma"), store.recentEntries().map { it.text })
        assertEquals(betaAgain.id, store.recentEntries().first().id)
    }

    @Test
    fun pinCapIs10AndUnpinningEnforcesUnpinnedCap() {
        val now = AtomicLong(1_000L)
        val store = newStore(nowMs = now)

        val entries = (1..11).map { i ->
            store.record("item-$i", copiedAtMs = now.getAndAdd(1_000L))!!
        }
        for (i in 0 until EncryptedClipboardStore.MAX_PINNED) {
            assertTrue("Expected pin $i to succeed", store.setPinned(entries[i].id, true))
        }
        assertEquals(10, store.pinnedEntries().size)
        assertFalse("11th pin must be rejected", store.setPinned(entries[10].id, true))
        assertEquals(10, store.pinnedEntries().size)

        // Fill 30 unpinned entries, then unpin an older pinned item -> unpinned stays capped at 30.
        for (i in 12..40) {
            store.record("item-$i", copiedAtMs = now.getAndAdd(1_000L))
        }
        assertEquals(30, store.recentEntries().size)
        assertTrue(store.setPinned(entries[0].id, false))
        assertEquals(9, store.pinnedEntries().size)
        assertEquals(30, store.recentEntries().size)
    }

    @Test
    fun sensitiveClipsSensitiveEditorsAndBlankTextAreSkipped() {
        val file = File(tempFolder.root, "sensitive.enc")
        val store = newStore(file = file)

        assertNull(store.record("   \n\t  "))
        assertNull(store.record(null))
        assertNull(store.record("hunter2", isSensitiveClip = true))
        assertNull(store.record("123456", isSensitiveEditor = true))
        assertEquals(0, store.totalCount())
        assertFalse("No file should be created when nothing allowed was stored", file.exists())

        val ok = store.record("  normal text  ", isSensitiveClip = false, isSensitiveEditor = false)
        assertNotNull(ok)
        assertEquals("normal text", ok!!.text)
        assertFalse("toString must never leak clipboard text", ok.toString().contains("normal text"))
    }

    @Test
    fun clearUnpinnedKeepsPinnedItemsAndDisableWipesEverything() {
        val enabled = AtomicBoolean(true)
        val file = File(tempFolder.root, "clear.enc")
        val store = newStore(file = file, enabled = enabled)

        val p = store.record("keep-me", copiedAtMs = 1_000L)!!
        store.record("drop-1", copiedAtMs = 2_000L)
        store.record("drop-2", copiedAtMs = 3_000L)
        assertTrue(store.setPinned(p.id, true))

        assertEquals(2, store.clearUnpinned())
        assertEquals(listOf("keep-me"), store.pinnedEntries().map { it.text })
        assertTrue(store.recentEntries().isEmpty())
        assertTrue(file.exists())

        // Disabling stops capture and wipes storage including pinned items and encrypted file.
        enabled.set(false)
        assertEquals(1, store.onDisabledWipe())
        assertFalse(file.exists())
        assertEquals(0, store.totalCount())
        assertNull(store.record("should-not-store", copiedAtMs = 4_000L))
        assertFalse(file.exists())
    }

    @Test
    fun asyncPersistSkipsSupersededSnapshotsAndNeverResurrectsClearedData() {
        val file = File(tempFolder.root, "async-clip.enc")
        val cipher = JvmAesGcmCipher()
        val queued = ArrayList<Runnable>()
        val manualExecutor = Executor { queued.add(it) }
        val store = EncryptedClipboardStore(
            file = file,
            cipher = cipher,
            isEnabled = { true },
            clockMs = { 10_000L },
            idGenerator = { "c-${queued.size}" },
            persistExecutor = manualExecutor,
        )

        store.record("first-item", copiedAtMs = 1_000L)
        store.record("second-item", copiedAtMs = 2_000L)
        assertEquals(2, queued.size)
        // Before background I/O runs, disk hasn't been touched yet.
        assertFalse(file.exists())

        // Clearing supersedes earlier queued writes; draining all tasks must leave file deleted.
        store.clearAll()
        assertEquals(3, queued.size)
        for (task in queued) {
            task.run()
        }
        assertFalse(file.exists())

        // Fresh record + drain + warmUp reload verifies normal async persistence.
        queued.clear()
        store.record("persisted-after-clear", copiedAtMs = 3_000L)
        queued.forEach { it.run() }
        assertTrue(file.exists())

        val reloaded = newStore(file = file, cipher = cipher)
        reloaded.warmUp()
        assertEquals(listOf("persisted-after-clear"), reloaded.recentEntries().map { it.text })
    }

    private class JvmAesGcmCipher : SecretCipher {
        private val rng = SecureRandom()
        private var key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun encrypt(plaintext: ByteArray): ByteArray {
            val iv = ByteArray(SecretStore.GCM_IV_LENGTH_BYTES).also { rng.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            return iv + cipher.doFinal(plaintext)
        }

        override fun decrypt(ivAndCiphertext: ByteArray): ByteArray {
            val iv = ivAndCiphertext.copyOfRange(0, SecretStore.GCM_IV_LENGTH_BYTES)
            val body = ivAndCiphertext.copyOfRange(SecretStore.GCM_IV_LENGTH_BYTES, ivAndCiphertext.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            return cipher.doFinal(body)
        }

        override fun resetKey() {
            key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }
}
