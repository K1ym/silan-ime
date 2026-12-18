package io.silan.ime

import io.silan.ime.ai.AiTaskRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebugPairingReceiverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun privateOrLoopbackGuardAllowsLocalAndPrivateNetworksAndRejectsPublicHosts() {
        assertTrue(DebugPairingReceiver.isPrivateOrLoopbackUrl("http://127.0.0.1:4731"))
        assertTrue(DebugPairingReceiver.isPrivateOrLoopbackUrl("http://localhost:4731"))
        assertTrue(DebugPairingReceiver.isPrivateOrLoopbackUrl("http://10.144.144.1:4731"))
        assertTrue(DebugPairingReceiver.isPrivateOrLoopbackUrl("http://192.168.1.20:4731"))
        assertTrue(DebugPairingReceiver.isPrivateOrLoopbackUrl("http://172.16.5.2:4731"))
        assertTrue(DebugPairingReceiver.isPrivateOrLoopbackUrl("http://100.100.1.2:4731"))
        assertTrue(DebugPairingReceiver.isPrivateOrLoopbackUrl("https://10.144.144.1:4731"))

        assertFalse(DebugPairingReceiver.isPrivateOrLoopbackUrl("https://example.com"))
        assertFalse(DebugPairingReceiver.isPrivateOrLoopbackUrl("http://example.com:4731"))
        assertFalse(DebugPairingReceiver.isPrivateOrLoopbackUrl("https://8.8.8.8:4731"))
        assertFalse(DebugPairingReceiver.isPrivateOrLoopbackUrl("not-a-url"))
    }

    @Test
    fun safePairUrlFileRejectsTraversalAndAllowsSimpleBasename() {
        val base = tempFolder.root
        val ok = DebugPairingReceiver.resolveSafePairUrlFile(base, ".pair_url.tmp")
        assertNotNull(ok)
        assertEquals(".pair_url.tmp", ok!!.name)

        assertNull(DebugPairingReceiver.resolveSafePairUrlFile(base, "../secret"))
        assertNull(DebugPairingReceiver.resolveSafePairUrlFile(base, "sub/file"))
        assertNull(DebugPairingReceiver.resolveSafePairUrlFile(base, "/etc/passwd"))
        assertNull(DebugPairingReceiver.resolveSafePairUrlFile(base, ".."))
        assertNull(DebugPairingReceiver.resolveSafePairUrlFile(base, ""))
    }

    @Test
    fun buildProbeRequestCoversAllFourM5TasksAndRejectsUnknown() {
        assertTrue(DebugPairingReceiver.buildProbeRequest("rewrite", null) is AiTaskRequest.Rewrite)
        assertTrue(DebugPairingReceiver.buildProbeRequest("ask_silan", null) is AiTaskRequest.AskSilan)
        assertTrue(DebugPairingReceiver.buildProbeRequest("complete", null) is AiTaskRequest.Complete)
        assertTrue(DebugPairingReceiver.buildProbeRequest("voice_polish", null) is AiTaskRequest.VoicePolish)
        assertNull(DebugPairingReceiver.buildProbeRequest("shell_exec", null))
    }
}
