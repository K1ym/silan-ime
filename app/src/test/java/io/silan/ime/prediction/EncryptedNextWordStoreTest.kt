package io.silan.ime.prediction

import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class EncryptedNextWordStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStore(
        file: File = File(tempFolder.root, "next-word.enc"),
        cipher: SecretCipher = TestAesGcmCipher(),
        seed: NextWordSeedTable = NextWordSeedTable.EMPTY,
        nowMs: AtomicLong = AtomicLong(1_000_000L),
        maxPrefixes: Int = EncryptedNextWordStore.MAX_PREFIXES,
        maxNextPerPrefix: Int = EncryptedNextWordStore.MAX_NEXT_PER_PREFIX,
        maxTotalPairs: Int = EncryptedNextWordStore.MAX_TOTAL_PAIRS,
        maxSuppressedTotal: Int = EncryptedNextWordStore.MAX_SUPPRESSED_TOTAL,
    ): EncryptedNextWordStore = EncryptedNextWordStore(
        file = file,
        cipher = cipher,
        seedTableProvider = { seed },
        clockMs = { nowMs.get() },
        maxPrefixes = maxPrefixes,
        maxNextPerPrefix = maxNextPerPrefix,
        maxTotalPairs = maxTotalPairs,
        maxSuppressedTotal = maxSuppressedTotal,
    )

    @Test
    fun learnsRanksByFrequencyThenRecencyAndPlacesUserAheadOfSeed() {
        val now = AtomicLong(10_000L)
        val file = File(tempFolder.root, "ranking.enc")
        val cipher = TestAesGcmCipher()
        val seed = NextWordSeedTable.fromMap(
            mapOf("谢谢" to listOf("大家", "你", "邀请", "各位")),
        )
        val store = newStore(file = file, cipher = cipher, seed = seed, nowMs = now)

        // Before learning, seed suggestions appear in seed order.
        assertEquals(listOf("大家", "你", "邀请", "各位"), store.suggest("谢谢", maxResults = 6))

        // Learn ("谢谢" -> "老板") once, ("谢谢" -> "老师") twice, ("谢谢" -> "同事") once more recently.
        assertTrue(store.recordPair("谢谢", "老板", nowMs = now.addAndGet(1000L)))
        assertTrue(store.recordPair("谢谢", "老师", nowMs = now.addAndGet(1000L)))
        assertTrue(store.recordPair("谢谢", "老师", nowMs = now.addAndGet(1000L)))
        assertTrue(store.recordPair("谢谢", "同事", nowMs = now.addAndGet(1000L)))

        // User-learned words rank ahead of seed: count desc (老师=2), then recency desc (同事 > 老板), then seed.
        assertEquals(
            listOf("老师", "同事", "老板", "大家", "你", "邀请"),
            store.suggest("谢谢", maxResults = 6),
        )

        // Encrypted at rest: zero plaintext Chinese words appear in the file.
        val rawDisk = file.readText(StandardCharsets.UTF_8)
        assertTrue(rawDisk.startsWith(SecretStore.ENVELOPE_PREFIX))
        assertFalse(rawDisk.contains("谢谢"))
        assertFalse(rawDisk.contains("老师"))
        assertFalse(rawDisk.contains("老板"))

        // Reloading from disk preserves exact ranking and counts.
        val reloaded = newStore(file = file, cipher = cipher, seed = seed, nowMs = now)
        assertEquals(
            listOf("老师", "同事", "老板", "大家", "你", "邀请"),
            reloaded.suggest("谢谢", maxResults = 6),
        )
        assertEquals(3, reloaded.learnedPairCount())
    }

    @Test
    fun sensitiveEditorAndNonChineseTokensAreNeverRecorded() {
        val file = File(tempFolder.root, "sensitive.enc")
        val store = newStore(file = file)

        assertFalse(store.recordPair("谢谢", "你", isSensitiveEditor = true))
        assertFalse(store.recordPair("hello", "world"))
        assertFalse(store.recordPair("谢谢", "1234"))
        assertFalse(store.recordPair("谢谢", "，"))
        assertFalse(store.recordPair("", "你"))
        assertFalse(store.recordPair("一二三四五六七八九十十一二", "你"))

        assertEquals(0, store.learnedPairCount())
        assertFalse(file.exists())
    }

    @Test
    fun enforcesPrefixPerPrefixTotalPairAndSuppressedBounds() {
        val now = AtomicLong(1_000L)
        val seedMap = mapOf(
            "我" to listOf("们", "的", "是", "在"),
            "你" to listOf("们", "的", "好", "是"),
        )
        val store = newStore(
            seed = NextWordSeedTable.fromMap(seedMap),
            nowMs = now,
            maxPrefixes = 3,
            maxNextPerPrefix = 2,
            maxTotalPairs = 4,
            maxSuppressedTotal = 2,
        )

        // Exceed per-prefix bound (2): keep top-count / most-recent continuations.
        store.recordPair("谢谢", "一", nowMs = now.addAndGet(100))
        store.recordPair("谢谢", "二", nowMs = now.addAndGet(100))
        store.recordPair("谢谢", "二", nowMs = now.addAndGet(100))
        store.recordPair("谢谢", "三", nowMs = now.addAndGet(100))
        assertEquals(listOf("二", "三"), store.suggest("谢谢"))

        // Exceed prefix bound (3) and total pair bound (4).
        store.recordPair("明天", "见", nowMs = now.addAndGet(100))
        store.recordPair("明天", "早", nowMs = now.addAndGet(100))
        store.recordPair("今天", "好", nowMs = now.addAndGet(100))
        store.recordPair("今天", "忙", nowMs = now.addAndGet(100))
        store.recordPair("晚上", "吃", nowMs = now.addAndGet(100))

        assertTrue(store.prefixCount() <= 3)
        assertTrue(store.learnedPairCount() <= 4)

        // Exceed suppressed tombstone bound (2).
        assertTrue(store.removePair("我", "们"))
        assertTrue(store.removePair("我", "的"))
        assertTrue(store.removePair("你", "们"))
        assertEquals(2, store.suppressedPairCount())
    }

    @Test
    fun removePairDeletesLearnedAndSuppressesSeedUntilExplicitlyReTyped() {
        val file = File(tempFolder.root, "remove.enc")
        val cipher = TestAesGcmCipher()
        val seed = NextWordSeedTable.fromMap(mapOf("谢谢" to listOf("大家", "你", "邀请")))
        val store = newStore(file = file, cipher = cipher, seed = seed)

        store.recordPair("谢谢", "老板")
        assertEquals(listOf("老板", "大家", "你", "邀请"), store.suggest("谢谢"))

        // Removing a user-learned pair deletes it immediately.
        assertTrue(store.removePair("谢谢", "老板"))
        assertEquals(listOf("大家", "你", "邀请"), store.suggest("谢谢"))

        // Removing a seeded pair suppresses it and persists the tombstone across reload.
        assertTrue(store.removePair("谢谢", "大家"))
        assertEquals(listOf("你", "邀请"), store.suggest("谢谢"))

        val reloaded = newStore(file = file, cipher = cipher, seed = seed)
        assertEquals(listOf("你", "邀请"), reloaded.suggest("谢谢"))
        assertEquals(1, reloaded.suppressedPairCount())

        // Explicitly typing the pair again re-enables and promotes it.
        assertTrue(reloaded.recordPair("谢谢", "大家"))
        assertEquals(listOf("大家", "你", "邀请"), reloaded.suggest("谢谢"))
        assertEquals(0, reloaded.suppressedPairCount())
    }

    @Test
    fun clearWipesMemoryAndDeletesEncryptedFile() {
        val file = File(tempFolder.root, "clear.enc")
        val cipher = TestAesGcmCipher()
        val seed = NextWordSeedTable.fromMap(mapOf("谢谢" to listOf("大家", "你")))
        val store = newStore(file = file, cipher = cipher, seed = seed)

        store.recordPair("谢谢", "老板")
        store.removePair("谢谢", "大家")
        assertTrue(file.exists())

        val cleared = store.clear()
        assertEquals(2, cleared)
        assertEquals(0, store.learnedPairCount())
        assertEquals(0, store.suppressedPairCount())
        assertFalse(file.exists())
        // Seed is restored cleanly once tombstones are cleared.
        assertEquals(listOf("大家", "你"), store.suggest("谢谢"))
    }

    @Test
    fun corruptFileFailsClosedAndWipes() {
        val file = File(tempFolder.root, "corrupt.enc")
        file.writeText("v1:not-valid-base64-payload!!!\n", StandardCharsets.UTF_8)

        val store = newStore(file = file)
        assertEquals(0, store.learnedPairCount())
        assertFalse(file.exists())
    }

    @Test
    fun seedTableParsesTsvAndSkipsCommentsAndInvalidEntries() {
        val tsv = """
            # comment line
            谢谢	大家,你,邀请,大家,123
            invalid	大家
            我们	的,可以
        """.trimIndent()
        val table = NextWordSeedTable.parse(ByteArrayInputStream(tsv.toByteArray(StandardCharsets.UTF_8)))
        assertEquals(2, table.prefixCount)
        assertEquals(listOf("大家", "你", "邀请"), table.lookup("谢谢"))
        assertEquals(listOf("的", "可以"), table.lookup("我们"))
        assertTrue(table.lookup("invalid").isEmpty())
    }

    @Test
    fun toStringNeverLeaksWords() {
        val store = newStore()
        store.recordPair("秘密词", "隐私词")
        val rendered = store.toString()
        assertFalse(rendered.contains("秘密词"))
        assertFalse(rendered.contains("隐私词"))
        assertTrue(rendered.contains("learnedPairs=1"))
    }

    private class TestAesGcmCipher : SecretCipher {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        private val random = SecureRandom()

        override fun encrypt(plaintext: ByteArray): ByteArray {
            val iv = ByteArray(SecretStore.GCM_IV_LENGTH_BYTES).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            val ct = cipher.doFinal(plaintext)
            return ByteArray(iv.size + ct.size).also { out ->
                System.arraycopy(iv, 0, out, 0, iv.size)
                System.arraycopy(ct, 0, out, iv.size, ct.size)
            }
        }

        override fun decrypt(envelope: ByteArray): ByteArray {
            val iv = envelope.copyOfRange(0, SecretStore.GCM_IV_LENGTH_BYTES)
            val ct = envelope.copyOfRange(SecretStore.GCM_IV_LENGTH_BYTES, envelope.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv))
            return cipher.doFinal(ct)
        }

        override fun resetKey() = Unit
    }
}
