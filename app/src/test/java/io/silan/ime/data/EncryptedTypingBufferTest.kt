package io.silan.ime.data

import io.silan.ime.ai.AiJson
import io.silan.ime.ai.SecretCipher
import io.silan.ime.ai.SecretStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class EncryptedTypingBufferTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleEvent(
        id: String,
        text: String = "周四下午三点开会，我提前到",
        appLabel: String? = "微信",
        pkg: String? = "com.tencent.mm",
        occurredAtMs: Long = 1_765_867_200_000L,
        kind: TypingEventKind = TypingEventKind.COMMITTED_TEXT,
    ): TypingEventRecord = TypingEventRecord(
        clientEventId = id,
        kind = kind,
        scene = "chat",
        appLabel = appLabel,
        text = text,
        meta = if (kind == TypingEventKind.AI_REWRITE) mapOf("action" to "polish") else emptyMap(),
        occurredAtMs = occurredAtMs,
        localPackageName = pkg,
    )

    @Test
    fun encryptsRecordsOnDiskWithoutPlaintextAndReloadsAcrossInstances() {
        val file = File(tempFolder.root, EncryptedTypingBuffer.BUFFER_FILE_NAME)
        val cipher = JvmAesGcmCipher()
        val now = AtomicLong(1_765_867_200_000L)

        val buffer1 = EncryptedTypingBuffer(file = file, cipher = cipher, clockMs = { now.get() })
        assertFalse("Buffer must not create a file before any event is appended", file.exists())

        assertTrue(buffer1.append(sampleEvent("id-1", text = "UniquePlaintextSentenceXYZ", appLabel = "SecretWeChat")))
        assertTrue(file.exists())

        // On-disk content must be encrypted envelopes with zero plaintext leakage.
        val rawDisk = file.readText(StandardCharsets.UTF_8)
        assertTrue(rawDisk.startsWith(SecretStore.ENVELOPE_PREFIX))
        assertFalse(rawDisk.contains("UniquePlaintextSentenceXYZ"))
        assertFalse(rawDisk.contains("SecretWeChat"))
        assertFalse(rawDisk.contains("com.tencent.mm"))
        assertFalse(rawDisk.contains("id-1"))

        // Fresh instance decrypts cleanly.
        val buffer2 = EncryptedTypingBuffer(file = file, cipher = cipher, clockMs = { now.get() })
        val items = buffer2.snapshotAll()
        assertEquals(1, items.size)
        assertEquals("id-1", items[0].clientEventId)
        assertEquals("UniquePlaintextSentenceXYZ", items[0].text)
        assertEquals("SecretWeChat", items[0].appLabel)
        assertEquals("com.tencent.mm", items[0].localPackageName)
    }

    @Test
    fun zeroDiskWriteWhenWriteNotAllowed() {
        val file = File(tempFolder.root, EncryptedTypingBuffer.BUFFER_FILE_NAME)
        val allowed = AtomicBoolean(false)
        val buffer = EncryptedTypingBuffer(
            file = file,
            cipher = JvmAesGcmCipher(),
            isWriteAllowed = { allowed.get() },
        )

        assertFalse(buffer.append(sampleEvent("id-blocked")))
        assertFalse("Unpaired / sync-off must never create a file on disk", file.exists())
        assertEquals(0, buffer.stats().count)
    }

    @Test
    fun enforces500EntryFifoLimitAnd7DayExpiryAndByteCap() {
        val file = File(tempFolder.root, EncryptedTypingBuffer.BUFFER_FILE_NAME)
        val cipher = JvmAesGcmCipher()
        val now = AtomicLong(1_765_867_200_000L)

        // 1. 500-entry FIFO bound
        val buffer = EncryptedTypingBuffer(file = file, cipher = cipher, clockMs = { now.get() })
        for (i in 1..505) {
            assertTrue(buffer.append(sampleEvent("evt-$i", text = "消息编号 $i 测试内容", occurredAtMs = now.get() + i)))
        }
        val stats = buffer.stats()
        assertEquals(EncryptedTypingBuffer.DEFAULT_MAX_ENTRIES, stats.count)
        val all = buffer.snapshotAll()
        assertEquals("evt-6", all.first().clientEventId)
        assertEquals("evt-505", all.last().clientEventId)

        // 2. 7-day expiry prunes stale entries
        now.addAndGet(EncryptedTypingBuffer.DEFAULT_MAX_AGE_MS + 10_000L)
        assertEquals(0, buffer.stats().count)
        assertFalse("Empty buffer file should be deleted after expiry", file.exists())

        // 3. Tight byte-cap FIFO bound
        val smallCapFile = File(tempFolder.root, "small-cap.enc")
        val smallCap = EncryptedTypingBuffer(
            file = smallCapFile,
            cipher = cipher,
            clockMs = { now.get() },
            maxEntries = 500,
            maxTotalBytes = 1_200L,
        )
        for (i in 1..10) {
            smallCap.append(sampleEvent("cap-$i", text = "较长的测试句子内容 $i ".repeat(8), occurredAtMs = now.get() + i))
        }
        val capStats = smallCap.stats()
        assertTrue(capStats.count in 1..9)
        assertTrue(capStats.totalBytes <= 1_200L)
        assertEquals("cap-10", smallCap.snapshotAll().last().clientEventId)
    }

    @Test
    fun excludingPackageImmediatelyPurgesOnlyThatAppsPendingRecords() {
        val file = File(tempFolder.root, EncryptedTypingBuffer.BUFFER_FILE_NAME)
        val now = AtomicLong(1_765_867_200_000L)
        val buffer = EncryptedTypingBuffer(file = file, cipher = JvmAesGcmCipher(), clockMs = { now.get() })

        buffer.append(sampleEvent("wx-1", pkg = "com.tencent.mm", appLabel = "微信"))
        buffer.append(sampleEvent("lark-1", pkg = "com.ss.android.lark", appLabel = "飞书"))
        buffer.append(sampleEvent("wx-2", pkg = "com.tencent.mm", appLabel = "微信"))

        val removed = buffer.removeByPackage("COM.TENCENT.MM")
        assertEquals(2, removed)
        val remaining = buffer.snapshotAll()
        assertEquals(1, remaining.size)
        assertEquals("lark-1", remaining[0].clientEventId)

        // Removing the final entry deletes the buffer file completely.
        assertEquals(1, buffer.removeByPackage("com.ss.android.lark"))
        assertFalse(file.exists())
    }

    @Test
    fun exportJsonOmitsLocalPackageNameAndClearDeletesFile() {
        val file = File(tempFolder.root, EncryptedTypingBuffer.BUFFER_FILE_NAME)
        val now = AtomicLong(1_765_867_200_000L)
        val buffer = EncryptedTypingBuffer(file = file, cipher = JvmAesGcmCipher(), clockMs = { now.get() })

        buffer.append(sampleEvent("exp-1", kind = TypingEventKind.AI_REWRITE))
        val exported = buffer.exportJson()
        val parsed = AiJson.parseObjectOrNull(exported)!!
        assertEquals(1L, parsed["count"])
        val events = parsed["events"] as List<*>
        assertEquals(1, events.size)
        val first = events[0] as Map<*, *>
        assertEquals("exp-1", first["clientEventId"])
        assertEquals("ai_rewrite", first["kind"])
        assertEquals("微信", first["appLabel"])
        assertFalse("Exported JSON must not expose localPackageName", first.containsKey("localPackageName"))

        buffer.clear()
        assertEquals(0, buffer.stats().count)
        assertFalse(file.exists())
    }

    @Test
    fun recoversCleanlyFromCorruptLinesOnDisk() {
        val file = File(tempFolder.root, EncryptedTypingBuffer.BUFFER_FILE_NAME)
        val cipher = JvmAesGcmCipher()
        val now = AtomicLong(1_765_867_200_000L)
        val buffer1 = EncryptedTypingBuffer(file = file, cipher = cipher, clockMs = { now.get() })
        buffer1.append(sampleEvent("good-1"))
        file.appendText("corrupt-line-without-prefix\nv1:not-valid-ciphertext\n", StandardCharsets.UTF_8)

        val buffer2 = EncryptedTypingBuffer(file = file, cipher = cipher, clockMs = { now.get() })
        val items = buffer2.snapshotAll()
        assertEquals(1, items.size)
        assertEquals("good-1", items[0].clientEventId)
    }

    private class JvmAesGcmCipher : SecretCipher {
        private val rng = SecureRandom()
        private var key: SecretKey = generateKey()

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
            key = generateKey()
        }

        private fun generateKey(): SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}
