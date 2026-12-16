package io.silan.ime.data

import io.silan.ime.pairing.PairingKeyValueEditor
import io.silan.ime.pairing.PairingKeyValueStore
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanPairingPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class TypingDataPrefsTest {

    private fun newPrefs(
        nowMs: AtomicLong = AtomicLong(1_765_867_200_000L),
    ): Triple<SilanPairingPrefs, TypingDataPrefs, CountingTypingStore> {
        val pairingPrefs = SilanPairingPrefs(InMemoryPairingStore())
        val typingStore = CountingTypingStore()
        val prefs = TypingDataPrefs(
            pairingPrefs = pairingPrefs,
            store = typingStore,
            clockMs = { nowMs.get() },
        )
        return Triple(pairingPrefs, prefs, typingStore)
    }

    private fun pairWithScopes(
        pairingPrefs: SilanPairingPrefs,
        scopes: Set<String> = setOf(
            SilanAuthClient.SCOPE_IME_ASSIST,
            SilanAuthClient.SCOPE_IME_MEMORY_WRITE,
        ),
    ) {
        pairingPrefs.savePairedSession(
            serverBaseUrl = "https://mac.tail.ts.net",
            environmentId = "env_1",
            environmentName = "MacBook Pro",
            grantedScopes = scopes,
            tokenExpiresAtMs = 9_999_999_999_000L,
        )
    }

    @Test
    fun reusesSilanPairingPrefsForOptInAndAppNameToggle() {
        val (pairingPrefs, prefs, _) = newPrefs()

        // Defaults: unpaired, sync OFF, app-name toggle ON.
        assertEquals(TypingSyncTier.OFF, prefs.effectiveTier())
        assertFalse(prefs.isCaptureActive())
        assertTrue(prefs.isIncludeAppNameEnabled())

        pairWithScopes(pairingPrefs)
        // Freshly paired session starts with sync OFF.
        assertEquals(TypingSyncTier.OFF, prefs.effectiveTier())
        assertFalse(prefs.isCaptureActive())

        // Enabling Task 5's opt-in checkbox activates Tier B (STANDARD) without a second pref.
        pairingPrefs.setTypingDataSyncEnabled(true)
        assertEquals(TypingSyncTier.STANDARD, prefs.effectiveTier())
        assertTrue(prefs.isCaptureActive())

        // Switching to Tier A keeps Task 5 pref ON.
        prefs.setTier(TypingSyncTier.AI_ONLY)
        assertTrue(pairingPrefs.isTypingDataSyncEnabled())
        assertEquals(TypingSyncTier.AI_ONLY, prefs.effectiveTier())

        // Switching to OFF flips Task 5 pref OFF.
        prefs.setTier(TypingSyncTier.OFF)
        assertFalse(pairingPrefs.isTypingDataSyncEnabled())
        assertEquals(TypingSyncTier.OFF, prefs.effectiveTier())
        assertFalse(prefs.isCaptureActive())

        // App-name toggle delegates directly to SilanPairingPrefs.
        prefs.setIncludeAppNameEnabled(false)
        assertFalse(pairingPrefs.isIncludeAppNameInSync())
        pairingPrefs.setIncludeAppNameInSync(true)
        assertTrue(prefs.isIncludeAppNameEnabled())
    }

    @Test
    fun pauseAndResumeGateCaptureAndAutoExpire() {
        val now = AtomicLong(1_765_867_200_000L)
        val (pairingPrefs, prefs, _) = newPrefs(now)
        pairWithScopes(pairingPrefs)
        prefs.setTier(TypingSyncTier.STANDARD)
        assertTrue(prefs.isCaptureActive())

        prefs.pauseOneHour()
        assertTrue(prefs.isPaused())
        assertFalse(prefs.isCaptureActive())
        assertNotNull(prefs.formatPauseRemaining())

        // Manual resume immediately restores capture.
        prefs.resume()
        assertFalse(prefs.isPaused())
        assertTrue(prefs.isCaptureActive())
        assertNull(prefs.formatPauseRemaining())

        // Auto-expires once clock passes pause deadline.
        prefs.pauseForMillis(60_000L)
        assertFalse(prefs.isCaptureActive())
        now.addAndGet(60_000L)
        assertFalse(prefs.isPaused())
        assertTrue(prefs.isCaptureActive())
    }

    @Test
    fun excludeAndIncludePackagesAndZeroWritesWhenUnpairedOrOff() {
        val (pairingPrefs, prefs, typingStore) = newPrefs()

        // Unpaired: recordRecentApp writes nothing.
        prefs.recordRecentApp("com.tencent.mm", "微信")
        assertEquals(0, typingStore.writeCount)

        pairWithScopes(pairingPrefs)
        // Paired but sync OFF: recordRecentApp still writes nothing.
        prefs.recordRecentApp("com.tencent.mm", "微信")
        assertEquals(0, typingStore.writeCount)

        // Opt-in ON: non-sensitive recent app is recorded; hard-blocked finance app is ignored.
        pairingPrefs.setTypingDataSyncEnabled(true)
        prefs.recordRecentApp("com.eg.android.AlipayGphone", "支付宝")
        assertEquals(0, typingStore.writeCount)

        prefs.recordRecentApp("com.tencent.mm", "微信")
        assertEquals(1, prefs.recentApps().size)
        assertEquals("微信", prefs.recentApps()[0].appLabel)

        // Exclude / re-include round-trip.
        assertTrue(prefs.excludePackage("com.tencent.mm"))
        assertTrue(prefs.isPackageExcluded("com.tencent.mm"))
        assertTrue(prefs.includePackage("com.tencent.mm"))
        assertFalse(prefs.isPackageExcluded("com.tencent.mm"))

        // Hard-blocked apps are always excluded and cannot be removed.
        assertTrue(prefs.isPackageExcluded("com.eg.android.AlipayGphone"))
        assertFalse(prefs.includePackage("com.eg.android.AlipayGphone"))
        assertTrue(prefs.isPackageExcluded("com.eg.android.AlipayGphone"))
    }

    @Test
    fun missingMemoryWriteScopeDisablesCapture() {
        val (pairingPrefs, prefs, _) = newPrefs()
        pairWithScopes(pairingPrefs, scopes = setOf(SilanAuthClient.SCOPE_IME_ASSIST))
        pairingPrefs.setTypingDataSyncEnabled(true)
        assertFalse(prefs.hasMemoryWriteScope())
        assertFalse(prefs.isCaptureActive())
    }

    private class InMemoryPairingStore : PairingKeyValueStore {
        private val strings = HashMap<String, String>()
        private val longs = HashMap<String, Long>()
        private val booleans = HashMap<String, Boolean>()
        private val sets = HashMap<String, Set<String>>()

        override fun getString(key: String, default: String): String = strings[key] ?: default
        override fun getLong(key: String, default: Long): Long = longs[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun getStringSet(key: String): Set<String> = sets[key]?.toSet() ?: emptySet()
        override fun edit(block: PairingKeyValueEditor.() -> Unit) {
            object : PairingKeyValueEditor {
                override fun putString(key: String, value: String) { strings[key] = value }
                override fun putLong(key: String, value: Long) { longs[key] = value }
                override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }
                override fun putStringSet(key: String, values: Set<String>) { sets[key] = values.toSet() }
                override fun remove(key: String) {
                    strings.remove(key); longs.remove(key); booleans.remove(key); sets.remove(key)
                }
            }.block()
        }
    }

    private class CountingTypingStore : TypingKeyValueStore {
        var writeCount = 0
        private val strings = HashMap<String, String>()
        private val longs = HashMap<String, Long>()
        private val booleans = HashMap<String, Boolean>()
        private val sets = HashMap<String, Set<String>>()

        override fun getString(key: String, default: String): String = strings[key] ?: default
        override fun getLong(key: String, default: Long): Long = longs[key] ?: default
        override fun getBoolean(key: String, default: Boolean): Boolean = booleans[key] ?: default
        override fun getStringSet(key: String): Set<String> = sets[key]?.toSet() ?: emptySet()
        override fun edit(block: TypingKeyValueEditor.() -> Unit) {
            writeCount++
            object : TypingKeyValueEditor {
                override fun putString(key: String, value: String) { strings[key] = value }
                override fun putLong(key: String, value: Long) { longs[key] = value }
                override fun putBoolean(key: String, value: Boolean) { booleans[key] = value }
                override fun putStringSet(key: String, values: Set<String>) { sets[key] = values.toSet() }
                override fun remove(key: String) {
                    strings.remove(key); longs.remove(key); booleans.remove(key); sets.remove(key)
                }
            }.block()
        }
    }
}
