package io.silan.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceModelManifestTest {
    @Test
    fun defaultManifestPassesValidationAndMatchesPinnedTotals() {
        val spec = VoiceModelManifest.DEFAULT
        assertEquals(emptyList<String>(), VoiceModelManifest.validate(spec))
        assertEquals(4, spec.files.size)
        assertEquals(169_227_953L, spec.totalBytes)
        assertEquals("Apache-2.0", spec.license)
        assertTrue(spec.hasPunctuation)
        assertTrue(spec.mirrorBaseUrls.size >= 2)
        assertTrue(spec.mirrorBaseUrls.all { it.startsWith("https://") })
        assertTrue(VoiceModelManifest.isValidSha256(spec.officialTarballSha256))
    }

    @Test
    fun validateRejectsMalformedManifestEntries() {
        val bad = VoiceModelManifest.DEFAULT.copy(
            id = "../bad",
            officialTarballSha256 = "not-a-sha",
            mirrorBaseUrls = listOf("ftp://invalid.example.com"),
            files = listOf(
                VoiceModelFileSpec("../escape.onnx", -1L, "zzzz"),
            ),
        )
        val errors = VoiceModelManifest.validate(bad)
        assertTrue(errors.any { it.contains("Invalid model id") })
        assertTrue(errors.any { it.contains("officialTarballSha256") })
        assertTrue(errors.any { it.contains("Invalid mirror URL") })
        assertTrue(errors.any { it.contains("Invalid file name") })
        assertTrue(errors.any { it.contains("Non-positive sizeBytes") })
        assertTrue(errors.any { it.contains("Invalid sha256") })
        assertTrue(errors.any { it.contains("Required model file missing") })
    }

    @Test
    fun readyMarkerRoundTripsAndRejectsCorruptedJson() {
        val checksums = linkedMapOf(
            "encoder.int8.onnx" to "908596dcc137a73b95be908ca55e88caa1b3dbbe8027c171615f4b0609c5eb1e",
            "decoder.onnx" to "a1cbc9eac2d5e3fb6617a218c67ad6daaa7f4e0fd225f08b2c22ab0413c8c257",
        )
        val json = VoiceModelStore.formatReadyMarker("x-asr-test", checksums)
        val parsed = VoiceModelStore.parseReadyMarker(json)
        assertNotNull(parsed)
        assertEquals("x-asr-test", parsed!!.modelId)
        assertEquals(checksums, parsed.fileSha256s)

        assertNull(VoiceModelStore.parseReadyMarker("{}"))
        assertNull(VoiceModelStore.parseReadyMarker("{\"modelId\":\"x\",\"files\":{\"a\":\"short\"}}"))
        assertFalse(VoiceModelManifest.isValidFileName("a/b"))
        assertFalse(VoiceModelManifest.isValidFileName(".."))
    }
}
