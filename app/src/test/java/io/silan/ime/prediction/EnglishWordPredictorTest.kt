package io.silan.ime.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class EnglishWordPredictorTest {

    private fun samplePredictor(): EnglishWordPredictor {
        val yaml = """
            # Test dictionary
            ---
            name: test_en
            version: "1.0"
            ...
            the	the	240
            hello	hello	210
            help	help	200
            receive	receive	170
            GitHub	github	175
            Silan	silan	180
            TypeScript	typescript	160
            https	https	150
        """.trimIndent()
        val entries = EnglishWordPredictor.parseRimeDictYaml(
            ByteArrayInputStream(yaml.toByteArray(StandardCharsets.UTF_8)),
        )
        return EnglishWordPredictor(entries)
    }

    @Test
    fun suggestsPrefixMatchesWithCanonicalCasingAndUserCapitalization() {
        val predictor = samplePredictor()
        assertEquals(8, predictor.wordCount)

        // Canonical proper/tech casing preserved even when typed lowercase.
        assertEquals("GitHub", predictor.suggest("gith").first())
        assertEquals("Silan", predictor.suggest("sila").first())
        assertEquals("TypeScript", predictor.suggest("type").first())

        // Regular lowercase words mirror user's leading capital or ALL CAPS.
        assertEquals("Hello", predictor.suggest("Hel").first())
        assertEquals("HTTPS", predictor.suggest("HTT").first())
    }

    @Test
    fun correctsAdjacentTranspositionsDeletionsAndContractions() {
        val predictor = samplePredictor()

        assertTrue(predictor.suggest("teh").contains("the"))
        assertTrue(predictor.suggest("recieve").contains("receive"))
        assertTrue(predictor.suggest("thhe").contains("the"))
        assertEquals("don't", predictor.suggest("dont").first())
        assertEquals("I'm", predictor.suggest("im").first())
    }

    @Test
    fun extractsTrailingEnglishPrefixSafely() {
        assertEquals("gith", EnglishWordPredictor.extractTrailingEnglishPrefix("using gith"))
        assertEquals("don't", EnglishWordPredictor.extractTrailingEnglishPrefix("I don't"))
        assertNull(EnglishWordPredictor.extractTrailingEnglishPrefix("hello "))
        assertNull(EnglishWordPredictor.extractTrailingEnglishPrefix("a"))
        assertNull(EnglishWordPredictor.extractTrailingEnglishPrefix("中文"))
    }
}
