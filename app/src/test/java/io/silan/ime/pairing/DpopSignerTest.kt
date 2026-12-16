package io.silan.ime.pairing

import io.silan.ime.ai.AiJson
import io.silan.ime.ai.SecretStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

class DpopSignerTest {

    private fun fixedTestKeyPair(): KeyPair {
        val kf = KeyFactory.getInstance("EC")
        val privBytes = SecretStore.decodeBase64(VECTOR_PKCS8_B64)
        val pubBytes = SecretStore.decodeBase64(VECTOR_SPKI_B64)
        val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privBytes))
        val pub = kf.generatePublic(X509EncodedKeySpec(pubBytes))
        return KeyPair(pub, priv)
    }

    @Test
    fun exportsPublicJwkWithExact32ByteUnsignedCoordinatesAndMatchesSilanThumbprint() {
        val signer = DpopSigner(JvmDpopKeyProvider(fixedTestKeyPair()))
        val jwk = signer.publicJwk()

        // VECTOR key has x[0] == 0x00 (31-byte BigInteger needing left-pad) and y[0] == 0xEA (33-byte signed BigInteger).
        assertEquals("EC", jwk.kty)
        assertEquals("P-256", jwk.crv)
        assertEquals(VECTOR_EXPECTED_X, jwk.x)
        assertEquals(VECTOR_EXPECTED_Y, jwk.y)
        assertEquals(32, DpopSigner.base64UrlDecode(jwk.x).size)
        assertEquals(32, DpopSigner.base64UrlDecode(jwk.y).size)
        assertEquals(0, DpopSigner.base64UrlDecode(jwk.x)[0].toInt() and 0xFF)
        assertEquals(234, DpopSigner.base64UrlDecode(jwk.y)[0].toInt() and 0xFF)
        assertEquals(VECTOR_EXPECTED_THUMBPRINT, jwk.thumbprint())
        assertEquals(VECTOR_EXPECTED_THUMBPRINT, signer.thumbprint())
    }

    @Test
    fun bigIntToUnsigned32BytesHandlesLeadingSignZeroAndShortValues() {
        val shortVal = BigInteger("1", 16)
        val shortBytes = DpopSigner.bigIntToUnsigned32Bytes(shortVal)
        assertEquals(32, shortBytes.size)
        assertEquals(1, shortBytes[31].toInt())
        assertTrue((0..30).all { shortBytes[it] == 0.toByte() })

        val highBitHex = "EA" + "11".repeat(31)
        val highBitVal = BigInteger(highBitHex, 16)
        assertEquals(33, highBitVal.toByteArray().size) // signed leading 0x00
        val highBytes = DpopSigner.bigIntToUnsigned32Bytes(highBitVal)
        assertEquals(32, highBytes.size)
        assertEquals(0xEA, highBytes[0].toInt() and 0xFF)
        assertEquals(0x11, highBytes[31].toInt() and 0xFF)
    }

    @Test
    fun derToP1363Handles33ByteSignedRAnd31ByteShortS() {
        // r has MSB 0x80 -> 33 bytes in DER (0x00 + 32 bytes); s is 31 bytes -> needs leading 0x00 in P1363.
        val rUnsigned = ByteArray(32) { i -> if (i == 0) 0x80.toByte() else (i + 1).toByte() }
        val rDer = byteArrayOf(0x00) + rUnsigned
        val sShort = ByteArray(31) { i -> (0x20 + i).toByte() }

        val der = buildDerSequence(rDer, sShort)
        val p1363 = DpopSigner.derToP1363(der)

        assertEquals(64, p1363.size)
        assertArrayEquals(rUnsigned, p1363.copyOfRange(0, 32))
        assertEquals(0, p1363[32].toInt())
        assertArrayEquals(sShort, p1363.copyOfRange(33, 64))
    }

    @Test(expected = IllegalArgumentException::class)
    fun derToP1363RejectsTrailingBytes() {
        val r = ByteArray(32) { 0x01 }
        val s = ByteArray(32) { 0x02 }
        DpopSigner.derToP1363(buildDerSequence(r, s) + byteArrayOf(0x00))
    }

    @Test
    fun computesAccessTokenHashAndNormalizesHtuLikeSilan() {
        assertEquals(VECTOR_EXPECTED_ATH, DpopSigner.computeAccessTokenHash(VECTOR_SAMPLE_TOKEN))
        assertEquals(
            "https://example.com/api/ime/health",
            DpopSigner.normalizeHtu("HTTPS://Example.COM:443/api/ime/health?foo=bar#frag"),
        )
        assertEquals(
            "http://192.168.1.5:3773/oauth/token",
            DpopSigner.normalizeHtu("http://192.168.1.5:3773/oauth/token?x=1#y"),
        )
        assertEquals(
            "https://example.com/",
            DpopSigner.normalizeHtu("https://example.com"),
        )
        assertNull(DpopSigner.normalizeHtu("not-a-url"))
    }

    @Test
    fun createsVerifiableDpopProofsWithAndWithoutAthAndEmitsCrossCheckVector() {
        val keyPair = fixedTestKeyPair()
        val signer = DpopSigner(
            keyProvider = JvmDpopKeyProvider(keyPair),
            clockEpochSeconds = { VECTOR_IAT },
            jtiGenerator = { "ime-cross-check-token" },
        )

        val tokenProof = signer.createProof(
            method = "post",
            url = "https://my-mac.tail1234.ts.net/oauth/token?ignored=1#frag",
        )
        val resourceProof = signer.createProof(
            method = "GET",
            url = "https://my-mac.tail1234.ts.net/api/ime/health?probe=1#section",
            accessToken = VECTOR_SAMPLE_TOKEN,
            iatEpochSeconds = VECTOR_IAT,
            jti = "ime-cross-check-resource",
        )

        assertValidCompactProof(
            proof = tokenProof,
            keyPair = keyPair,
            expectedMethod = "POST",
            expectedHtu = "https://my-mac.tail1234.ts.net/oauth/token",
            expectedJti = "ime-cross-check-token",
            expectedIat = VECTOR_IAT,
            expectedAth = null,
        )
        assertValidCompactProof(
            proof = resourceProof,
            keyPair = keyPair,
            expectedMethod = "GET",
            expectedHtu = "https://my-mac.tail1234.ts.net/api/ime/health",
            expectedJti = "ime-cross-check-resource",
            expectedIat = VECTOR_IAT,
            expectedAth = VECTOR_EXPECTED_ATH,
        )

        // Header + payload segments must match the exact vector verified by Silan's @t3tools/shared/dpop verifyDpopProof.
        val tokenParts = tokenProof.split('.')
        val verifiedTokenParts = SERVER_VERIFIED_TOKEN_PROOF.split('.')
        assertEquals(verifiedTokenParts[0], tokenParts[0])
        assertEquals(verifiedTokenParts[1], tokenParts[1])

        val resourceParts = resourceProof.split('.')
        val verifiedResourceParts = SERVER_VERIFIED_RESOURCE_PROOF.split('.')
        assertEquals(verifiedResourceParts[0], resourceParts[0])
        assertEquals(verifiedResourceParts[1], resourceParts[1])

        // Re-verify the locked server-verified proofs locally with JCA as well.
        assertValidCompactProof(
            proof = SERVER_VERIFIED_TOKEN_PROOF,
            keyPair = keyPair,
            expectedMethod = "POST",
            expectedHtu = "https://my-mac.tail1234.ts.net/oauth/token",
            expectedJti = "ime-cross-check-token",
            expectedIat = VECTOR_IAT,
            expectedAth = null,
        )
        assertValidCompactProof(
            proof = SERVER_VERIFIED_RESOURCE_PROOF,
            keyPair = keyPair,
            expectedMethod = "GET",
            expectedHtu = "https://my-mac.tail1234.ts.net/api/ime/health",
            expectedJti = "ime-cross-check-resource",
            expectedIat = VECTOR_IAT,
            expectedAth = VECTOR_EXPECTED_ATH,
        )
    }

    @Test
    fun deleteKeyRemovesKeyAndToStringRedacts() {
        val provider = JvmDpopKeyProvider()
        val signer = DpopSigner(provider)
        assertFalse(signer.hasKey())
        val firstThumbprint = signer.thumbprint()
        assertTrue(signer.hasKey())
        assertFalse(signer.toString().contains(firstThumbprint))

        signer.deleteKey()
        assertFalse(signer.hasKey())
    }

    private fun assertValidCompactProof(
        proof: String,
        keyPair: KeyPair,
        expectedMethod: String,
        expectedHtu: String,
        expectedJti: String,
        expectedIat: Long,
        expectedAth: String?,
    ) {
        val parts = proof.split('.')
        assertEquals(3, parts.size)
        val headerStr = String(DpopSigner.base64UrlDecode(parts[0]), StandardCharsets.UTF_8)
        val payloadStr = String(DpopSigner.base64UrlDecode(parts[1]), StandardCharsets.UTF_8)
        val sigP1363 = DpopSigner.base64UrlDecode(parts[2])
        assertEquals(64, sigP1363.size)

        val header = AiJson.parseObjectOrNull(headerStr)
        assertNotNull(header)
        assertEquals("dpop+jwt", header!!["typ"])
        assertEquals("ES256", header["alg"])
        @Suppress("UNCHECKED_CAST")
        val jwk = header["jwk"] as Map<String, Any?>
        assertEquals("EC", jwk["kty"])
        assertEquals("P-256", jwk["crv"])
        assertEquals(VECTOR_EXPECTED_X, jwk["x"])
        assertEquals(VECTOR_EXPECTED_Y, jwk["y"])
        assertFalse("Public JWK must never expose private key 'd'", jwk.containsKey("d"))

        val payload = AiJson.parseObjectOrNull(payloadStr)
        assertNotNull(payload)
        assertEquals(expectedMethod, payload!!["htm"])
        assertEquals(expectedHtu, payload["htu"])
        assertEquals(expectedJti, payload["jti"])
        assertEquals(expectedIat, (payload["iat"] as Number).toLong())
        assertEquals(expectedAth, payload["ath"])

        // Verify signature with JCA by re-encoding P1363 -> DER.
        val der = p1363ToDer(sigP1363)
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(keyPair.public)
        verifier.update("${parts[0]}.${parts[1]}".toByteArray(StandardCharsets.UTF_8))
        assertTrue("ES256 signature must verify against public key", verifier.verify(der))
    }

    private fun buildDerSequence(rBytes: ByteArray, sBytes: ByteArray): ByteArray {
        val content = byteArrayOf(0x02, rBytes.size.toByte()) + rBytes +
            byteArrayOf(0x02, sBytes.size.toByte()) + sBytes
        return byteArrayOf(0x30, content.size.toByte()) + content
    }

    private fun p1363ToDer(p1363: ByteArray): ByteArray {
        val r = BigInteger(1, p1363.copyOfRange(0, 32)).toByteArray()
        val s = BigInteger(1, p1363.copyOfRange(32, 64)).toByteArray()
        return buildDerSequence(r, s)
    }

    companion object {
        // Fixed P-256 vector cross-checked against Silan's @t3tools/shared/dpop.
        private const val VECTOR_PKCS8_B64 =
            "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQg0c/W1/ptYnzODcHX3RmGEXt8XUVUeHvatfxyArag6aqhRANCAAQAjY+lb2F9YfUeyyA1GXwE/S2+5HB2LVFWbZf77xKeuuoBrx2jaReF6768E5ol5V7Ntk3W9gz+P0X1PB39q/za"
        private const val VECTOR_SPKI_B64 =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAI2PpW9hfWH1HssgNRl8BP0tvuRwdi1RVm2X++8SnrrqAa8do2kXheu+vBOaJeVezbZN1vYM/j9F9Twd/av82g=="
        private const val VECTOR_EXPECTED_X = "AI2PpW9hfWH1HssgNRl8BP0tvuRwdi1RVm2X--8Snro"
        private const val VECTOR_EXPECTED_Y = "6gGvHaNpF4XrvrwTmiXlXs22Tdb2DP4_RfU8Hf2r_No"
        private const val VECTOR_EXPECTED_THUMBPRINT = "Az91WleJ6fTrhHhaHejwPkp9lwK-rATezIPZMD9a4Bk"
        private const val VECTOR_SAMPLE_TOKEN = "silan_dpop_test_access_token_v1"
        private const val VECTOR_EXPECTED_ATH = "VXtmNvzFJsPqP3sFE4AoV4r8CMkVlqAH_Occ2xl_h1U"
        private const val VECTOR_IAT = 1765867200L

        // Proofs produced by Kotlin DpopSigner and verified with Silan's real verifyDpopProof (@t3tools/shared/dpop).
        private const val SERVER_VERIFIED_TOKEN_PROOF =
            "eyJ0eXAiOiJkcG9wK2p3dCIsImFsZyI6IkVTMjU2IiwiandrIjp7Imt0eSI6IkVDIiwiY3J2IjoiUC0yNTYiLCJ4IjoiQUkyUHBXOWhmV0gxSHNzZ05SbDhCUDB0dnVSd2RpMVJWbTJYLS04U25ybyIsInkiOiI2Z0d2SGFOcEY0WHJ2cndUbWlYbFhzMjJUZGIyRFA0X1JmVThIZjJyX05vIn19.eyJodG0iOiJQT1NUIiwiaHR1IjoiaHR0cHM6Ly9teS1tYWMudGFpbDEyMzQudHMubmV0L29hdXRoL3Rva2VuIiwianRpIjoiaW1lLWNyb3NzLWNoZWNrLXRva2VuIiwiaWF0IjoxNzY1ODY3MjAwfQ.adggJlsfx6-pH7qdNasMydMmqvmOipjvv7vUn1Eo9BaW6ZWCwBOptATIBFMTwmRKVD5EgCJ4CYkQ1X_n87UlBQ"
        private const val SERVER_VERIFIED_RESOURCE_PROOF =
            "eyJ0eXAiOiJkcG9wK2p3dCIsImFsZyI6IkVTMjU2IiwiandrIjp7Imt0eSI6IkVDIiwiY3J2IjoiUC0yNTYiLCJ4IjoiQUkyUHBXOWhmV0gxSHNzZ05SbDhCUDB0dnVSd2RpMVJWbTJYLS04U25ybyIsInkiOiI2Z0d2SGFOcEY0WHJ2cndUbWlYbFhzMjJUZGIyRFA0X1JmVThIZjJyX05vIn19.eyJodG0iOiJHRVQiLCJodHUiOiJodHRwczovL215LW1hYy50YWlsMTIzNC50cy5uZXQvYXBpL2ltZS9oZWFsdGgiLCJqdGkiOiJpbWUtY3Jvc3MtY2hlY2stcmVzb3VyY2UiLCJpYXQiOjE3NjU4NjcyMDAsImF0aCI6IlZYdG1OdnpGSnNQcVAzc0ZFNEFvVjRyOENNa1ZscUFIX09jYzJ4bF9oMVUifQ.W9NdJ642FUV_Ke7qKDAJFScVwdn3y1B-7U_e6d4VmvZd5e7LN344CdH1uGhnHR8D_9wWLUVG99sXqEWaAvwhBg"
    }
}
