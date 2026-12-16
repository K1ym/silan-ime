package io.silan.ime.phrases

import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import io.silan.ime.clipboard.ClipboardEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class EncryptedQuickPhraseStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(
        file: File = File(tempFolder.root, "phrases.enc"),
        cipher: SecretCipher = JvmAesGcmCipher(),
        nowMs: AtomicLong = AtomicLong(1_000_000L),
        seq: AtomicInteger = AtomicInteger(0),
    ): EncryptedQuickPhraseStore = EncryptedQuickPhraseStore(
        file = file,
        cipher = cipher,
        clockMs = { nowMs.get() },
        idGenerator = { "phrase-${seq.incrementAndGet()}" },
    )

    @Test
    fun emptyByDefaultAndStoresEncryptedOnDiskWithRedactedToString() {
        val file = File(tempFolder.root, "encrypted.enc")
        val cipher = JvmAesGcmCipher()
        val store = newStore(file = file, cipher = cipher)

        assertTrue(store.allEntries().isEmpty())
        assertEquals(0, store.count())
        assertFalse(file.exists())

        val secretAddr = "北京市朝阳区建国路 89 号院 12 号楼 1402"
        val added = store.add("  $secretAddr  ")
        assertTrue(added is QuickPhraseAddResult.Added)
        val entry = (added as QuickPhraseAddResult.Added).entry
        assertEquals(secretAddr, entry.text)
        assertFalse("toString must never leak phrase content", entry.toString().contains("建国路"))

        val rawDisk = file.readText(StandardCharsets.UTF_8)
        assertFalse("Plaintext must never touch disk", rawDisk.contains("建国路"))
        assertTrue(rawDisk.lines().filter { it.isNotBlank() }.all { it.startsWith(SecretStore.ENVELOPE_PREFIX) })

        val reloaded = newStore(file = file, cipher = cipher)
        assertEquals(listOf(secretAddr), reloaded.allEntries().map { it.text })
    }

    @Test
    fun enforces50PhraseCapAnd500CharLengthCap() {
        val store = newStore()

        // Length cap at 500 chars without splitting trailing surrogate pair.
        val longBase = "a".repeat(499) + "😀" + "tail"
        val addedLong = store.add(longBase) as QuickPhraseAddResult.Added
        assertEquals(499, addedLong.entry.text.length)

        val exact500 = "中".repeat(520)
        val added500 = store.add(exact500) as QuickPhraseAddResult.Added
        assertEquals(EncryptedQuickPhraseStore.MAX_PHRASE_CHARS, added500.entry.text.length)

        // Fill remaining slots up to MAX_PHRASES (50).
        for (i in 3..EncryptedQuickPhraseStore.MAX_PHRASES) {
            val res = store.add("常用语-$i")
            assertTrue("Expected add #$i to succeed", res is QuickPhraseAddResult.Added)
        }
        assertEquals(EncryptedQuickPhraseStore.MAX_PHRASES, store.count())

        // 51st phrase must be rejected with Full without evicting existing entries.
        assertEquals(QuickPhraseAddResult.Full, store.add("第51条"))
        assertEquals(EncryptedQuickPhraseStore.MAX_PHRASES, store.count())
        assertEquals(QuickPhraseAddResult.Empty, store.add("   \n\t "))
    }

    @Test
    fun editDeleteReorderAndClearPersistCorrectly() {
        val file = File(tempFolder.root, "ops.enc")
        val cipher = JvmAesGcmCipher()
        val now = AtomicLong(10_000L)
        val store = newStore(file = file, cipher = cipher, nowMs = now)

        val e1 = (store.add("alpha") as QuickPhraseAddResult.Added).entry
        val e2 = (store.add("beta") as QuickPhraseAddResult.Added).entry
        val e3 = (store.add("gamma") as QuickPhraseAddResult.Added).entry

        // Edit in place preserves order and rejects blank or duplicate of another entry.
        now.set(20_000L)
        assertEquals(QuickPhraseUpdateResult.Empty, store.update(e2.id, "   "))
        assertEquals(QuickPhraseUpdateResult.Duplicate, store.update(e2.id, "alpha"))
        val edited = store.update(e2.id, "  beta-updated  ")
        assertTrue(edited is QuickPhraseUpdateResult.Updated)
        assertEquals(20_000L, (edited as QuickPhraseUpdateResult.Updated).entry.updatedAtMs)
        assertEquals(listOf("alpha", "beta-updated", "gamma"), store.allEntries().map { it.text })

        // Reorder: moveUp / moveDown / move.
        assertFalse(store.moveUp(e1.id))
        assertFalse(store.moveDown(e3.id))
        assertTrue(store.moveUp(e3.id))
        assertEquals(listOf("alpha", "gamma", "beta-updated"), store.allEntries().map { it.text })
        assertTrue(store.move(0, 2))
        assertEquals(listOf("gamma", "beta-updated", "alpha"), store.allEntries().map { it.text })

        // Verify persisted order after reload.
        val reloaded = newStore(file = file, cipher = cipher, nowMs = now)
        assertEquals(listOf("gamma", "beta-updated", "alpha"), reloaded.allEntries().map { it.text })

        // Delete removes one item.
        assertTrue(reloaded.delete(e2.id))
        assertEquals(listOf("gamma", "alpha"), reloaded.allEntries().map { it.text })

        // Clear deletes all items and removes backing encrypted file.
        assertEquals(2, reloaded.clearAll())
        assertTrue(reloaded.allEntries().isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun saveFromClipboardEntryAddsDeduplicatesAndCapsLength() {
        val store = newStore()
        val clip = ClipboardEntry(
            id = "clip-1",
            text = "linzhou@silan.app",
            copiedAtMs = 1_000L,
            pinned = false,
        )

        val first = store.saveFromClipboardEntry(clip)
        assertTrue(first is QuickPhraseAddResult.Added)
        assertEquals("linzhou@silan.app", (first as QuickPhraseAddResult.Added).entry.text)

        // Saving the same clipboard entry again detects duplicate cleanly.
        val second = store.saveFromClipboardEntry(clip)
        assertTrue(second is QuickPhraseAddResult.Duplicate)
        assertEquals(1, store.count())

        // Long clipboard entry is capped at 500 chars when saved as a quick phrase.
        val longClip = ClipboardEntry(
            id = "clip-2",
            text = "长地址".repeat(250),
            copiedAtMs = 2_000L,
            pinned = true,
        )
        val savedLong = store.saveFromClipboardEntry(longClip) as? QuickPhraseAddResult.Added
        assertNotNull(savedLong)
        assertEquals(EncryptedQuickPhraseStore.MAX_PHRASE_CHARS, savedLong!!.entry.text.length)
        assertEquals(2, store.count())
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
