package io.silan.ime.pairing

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Locale
import java.util.UUID

/** Public EC P-256 JWK embedded in the DPoP JWT header (never contains private key material `d`). */
data class DpopPublicJwk(
    val x: String,
    val y: String,
    val kty: String = "EC",
    val crv: String = "P-256",
) {
    /** RFC 7638 JWK thumbprint (base64url(SHA-256(canonical JSON with keys crv, kty, x, y))). */
    fun thumbprint(): String = DpopSigner.computeJwkThumbprint(this)

    internal fun toJsonObject(): String =
        """{"kty":"${DpopSigner.jsonEscape(kty)}","crv":"${DpopSigner.jsonEscape(crv)}","x":"${DpopSigner.jsonEscape(x)}","y":"${DpopSigner.jsonEscape(y)}"}"""
}

/** Backing key pair provider for [DpopSigner] (Android Keystore in production, pure JVM in tests). */
interface DpopKeyProvider {
    fun publicJwk(): DpopPublicJwk
    fun signDer(data: ByteArray): ByteArray
    fun deleteKey()
    fun hasKey(): Boolean
}

/**
 * Hardware-backed EC P-256 DPoP key stored inside `AndroidKeyStore`.
 * The private key is non-exportable and never leaves TEE/StrongBox.
 */
class AndroidKeyStoreDpopKeyProvider(
    private val alias: String = DEFAULT_KEY_ALIAS,
) : DpopKeyProvider {
    private val lock = Any()

    override fun hasKey(): Boolean = synchronized(lock) {
        val ks = loadKeyStore()
        ks.containsAlias(alias) && ks.getEntry(alias, null) is KeyStore.PrivateKeyEntry
    }

    override fun publicJwk(): DpopPublicJwk = synchronized(lock) {
        val entry = getOrCreateEntry()
        val pub = entry.certificate.publicKey as? ECPublicKey
            ?: throw IllegalStateException("DPoP key is not an EC public key")
        DpopSigner.ecPublicKeyToJwk(pub)
    }

    override fun signDer(data: ByteArray): ByteArray = synchronized(lock) {
        val entry = getOrCreateEntry()
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM)
        signature.initSign(entry.privateKey)
        signature.update(data)
        signature.sign()
    }

    override fun deleteKey() = synchronized(lock) {
        val ks = loadKeyStore()
        if (ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        }
    }

    private fun getOrCreateEntry(): KeyStore.PrivateKeyEntry {
        val ks = loadKeyStore()
        val existing = ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
        if (existing != null) return existing

        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE_NAME))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        generator.initialize(spec)
        generator.generateKeyPair()

        return ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
            ?: throw IllegalStateException("Failed to load generated DPoP key")
    }

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    companion object {
        const val DEFAULT_KEY_ALIAS = "silan_ime_dpop_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val CURVE_NAME = "secp256r1"
        private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    }
}

/** Pure-JVM EC P-256 key provider using the exact same JWK export and DER signing path for unit tests. */
class JvmDpopKeyProvider(
    initialKeyPair: KeyPair? = null,
) : DpopKeyProvider {
    private var keyPair: KeyPair? = initialKeyPair

    override fun hasKey(): Boolean = keyPair != null

    override fun publicJwk(): DpopPublicJwk {
        val pair = getOrCreateKeyPair()
        val pub = pair.public as? ECPublicKey
            ?: throw IllegalStateException("KeyPair does not hold an EC public key")
        return DpopSigner.ecPublicKeyToJwk(pub)
    }

    override fun signDer(data: ByteArray): ByteArray {
        val pair = getOrCreateKeyPair()
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initSign(pair.private)
        signature.update(data)
        return signature.sign()
    }

    override fun deleteKey() {
        keyPair = null
    }

    private fun getOrCreateKeyPair(): KeyPair {
        val existing = keyPair
        if (existing != null) return existing
        val generated = generateP256KeyPair()
        keyPair = generated
        return generated
    }

    companion object {
        fun generateP256KeyPair(): KeyPair {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"))
            return generator.generateKeyPair()
        }
    }
}

/**
 * RFC 9449 DPoP proof generator (`typ: "dpop+jwt"`, `alg: "ES256"`), compatible with
 * Silan's `verifyDpopProof` (`packages/shared/src/dpop.ts`).
 */
class DpopSigner(
    private val keyProvider: DpopKeyProvider,
    private val clockEpochSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
    private val jtiGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    fun hasKey(): Boolean = keyProvider.hasKey()

    fun publicJwk(): DpopPublicJwk = keyProvider.publicJwk()

    fun thumbprint(): String = keyProvider.publicJwk().thumbprint()

    fun deleteKey() = keyProvider.deleteKey()

    /**
     * Produces a compact JWS DPoP proof for [method] and [url].
     * Pass [accessToken] on resource requests to bind the RFC 9449 `ath` claim; omit it on `/oauth/token`.
     */
    fun createProof(
        method: String,
        url: String,
        accessToken: String? = null,
        iatEpochSeconds: Long = clockEpochSeconds(),
        jti: String = jtiGenerator(),
    ): String {
        val htm = method.trim().uppercase(Locale.US)
        require(htm.isNotEmpty()) { "HTTP method must not be blank" }
        val htu = normalizeHtu(url) ?: throw IllegalArgumentException("Invalid DPoP target URL")
        require(jti.isNotBlank()) { "DPoP jti must not be blank" }

        val jwk = keyProvider.publicJwk()
        val headerJson = """{"typ":"dpop+jwt","alg":"ES256","jwk":${jwk.toJsonObject()}}"""

        val ath = accessToken?.takeIf { it.isNotEmpty() }?.let { computeAccessTokenHash(it) }
        val payloadJson = buildString {
            append("""{"htm":"${jsonEscape(htm)}","htu":"${jsonEscape(htu)}","jti":"${jsonEscape(jti)}","iat":$iatEpochSeconds""")
            if (ath != null) {
                append(""","ath":"${jsonEscape(ath)}"""")
            }
            append('}')
        }

        val encodedHeader = base64UrlEncode(headerJson.toByteArray(StandardCharsets.UTF_8))
        val encodedPayload = base64UrlEncode(payloadJson.toByteArray(StandardCharsets.UTF_8))
        val signingInput = "$encodedHeader.$encodedPayload"
        val derSig = keyProvider.signDer(signingInput.toByteArray(StandardCharsets.UTF_8))
        val p1363Sig = derToP1363(derSig)
        val encodedSig = base64UrlEncode(p1363Sig)
        return "$signingInput.$encodedSig"
    }

    override fun toString(): String = "DpopSigner(hasKey=${hasKey()})"

    companion object {
        private const val P256_COORDINATE_BYTES = 32
        private const val P1363_SIGNATURE_BYTES = P256_COORDINATE_BYTES * 2

        fun createAndroid(alias: String = AndroidKeyStoreDpopKeyProvider.DEFAULT_KEY_ALIAS): DpopSigner =
            DpopSigner(AndroidKeyStoreDpopKeyProvider(alias))

        /**
         * Normalizes `htu` per RFC 9449 §4.2: lowercase scheme/host, strip default ports,
         * drop query and fragment, ensure at least `/` path. Matches WHATWG `new URL` used by Silan.
         */
        fun normalizeHtu(url: String): String? {
            val parsed = url.trim().toHttpUrlOrNull() ?: return null
            return parsed.newBuilder()
                .query(null)
                .fragment(null)
                .build()
                .toString()
        }

        /** RFC 9449 access token hash: `base64url(SHA-256(UTF-8(accessToken)))`. */
        fun computeAccessTokenHash(accessToken: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(accessToken.toByteArray(StandardCharsets.UTF_8))
            return base64UrlEncode(digest)
        }

        /** RFC 7638 JWK thumbprint with lexicographically ordered members (`crv`, `kty`, `x`, `y`). */
        fun computeJwkThumbprint(jwk: DpopPublicJwk): String {
            val canonical =
                """{"crv":"${jsonEscape(jwk.crv)}","kty":"${jsonEscape(jwk.kty)}","x":"${jsonEscape(jwk.x)}","y":"${jsonEscape(jwk.y)}"}"""
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(StandardCharsets.UTF_8))
            return base64UrlEncode(digest)
        }

        fun ecPublicKeyToJwk(publicKey: ECPublicKey): DpopPublicJwk {
            val point = publicKey.w
            val xBytes = bigIntToUnsigned32Bytes(point.affineX)
            val yBytes = bigIntToUnsigned32Bytes(point.affineY)
            return DpopPublicJwk(
                x = base64UrlEncode(xBytes),
                y = base64UrlEncode(yBytes),
            )
        }

        /**
         * Converts a non-negative [BigInteger] coordinate to an exact 32-byte unsigned big-endian
         * array (strips leading sign byte `0x00` and left-pads short values with `0x00`).
         */
        fun bigIntToUnsigned32Bytes(value: BigInteger): ByteArray {
            require(value.signum() >= 0) { "EC coordinate must be non-negative" }
            return toFixedUnsignedBytes(value.toByteArray(), P256_COORDINATE_BYTES)
        }

        /**
         * Converts an ASN.1 DER ECDSA signature (`SEQUENCE { INTEGER r, INTEGER s }`) produced by
         * JCA/AndroidKeyStore `SHA256withECDSA` into IEEE P1363 compact 64-byte `r(32) || s(32)`.
         */
        fun derToP1363(der: ByteArray): ByteArray {
            require(der.size >= 8 && der[0] == 0x30.toByte()) { "Invalid DER ECDSA signature header" }
            var offset = 1
            val (seqLen, seqLenBytes) = readDerLength(der, offset)
            offset += seqLenBytes
            require(offset + seqLen == der.size) { "DER sequence length mismatch" }

            require(offset < der.size && der[offset] == 0x02.toByte()) { "Missing DER INTEGER tag for r" }
            offset += 1
            val (rLen, rLenBytes) = readDerLength(der, offset)
            offset += rLenBytes
            require(rLen > 0 && offset + rLen <= der.size) { "Invalid DER length for r" }
            val rBytes = der.copyOfRange(offset, offset + rLen)
            offset += rLen

            require(offset < der.size && der[offset] == 0x02.toByte()) { "Missing DER INTEGER tag for s" }
            offset += 1
            val (sLen, sLenBytes) = readDerLength(der, offset)
            offset += sLenBytes
            require(sLen > 0 && offset + sLen == der.size) { "Invalid DER length for s" }
            val sBytes = der.copyOfRange(offset, offset + sLen)

            val rFixed = toFixedUnsignedBytes(rBytes, P256_COORDINATE_BYTES)
            val sFixed = toFixedUnsignedBytes(sBytes, P256_COORDINATE_BYTES)
            val out = ByteArray(P1363_SIGNATURE_BYTES)
            System.arraycopy(rFixed, 0, out, 0, P256_COORDINATE_BYTES)
            System.arraycopy(sFixed, 0, out, P256_COORDINATE_BYTES, P256_COORDINATE_BYTES)
            return out
        }

        private fun readDerLength(der: ByteArray, offset: Int): Pair<Int, Int> {
            require(offset < der.size) { "Truncated DER length" }
            val first = der[offset].toInt() and 0xFF
            if (first < 0x80) return first to 1
            val count = first and 0x7F
            require(count in 1..2 && offset + 1 + count <= der.size) { "Unsupported DER length encoding" }
            var len = 0
            for (i in 0 until count) {
                len = (len shl 8) or (der[offset + 1 + i].toInt() and 0xFF)
            }
            return len to (1 + count)
        }

        private fun toFixedUnsignedBytes(src: ByteArray, targetLen: Int): ByteArray {
            var start = 0
            while (start < src.size - 1 && src[start] == 0.toByte()) {
                start++
            }
            val effectiveLen = src.size - start
            require(effectiveLen <= targetLen) {
                "Integer value exceeds $targetLen bytes ($effectiveLen)"
            }
            val out = ByteArray(targetLen)
            System.arraycopy(src, start, out, targetLen - effectiveLen, effectiveLen)
            return out
        }

        private const val B64URL_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        /** Pure Kotlin RFC 4648 §5 base64url encoder without padding (works identically on JVM & Android). */
        fun base64UrlEncode(input: ByteArray): String {
            if (input.isEmpty()) return ""
            val out = StringBuilder(((input.size + 2) / 3) * 4)
            var i = 0
            while (i < input.size) {
                val b0 = input[i].toInt() and 0xFF
                val has1 = i + 1 < input.size
                val has2 = i + 2 < input.size
                val b1 = if (has1) input[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) input[i + 2].toInt() and 0xFF else 0
                out.append(B64URL_ALPHABET[b0 ushr 2])
                out.append(B64URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                if (has1) {
                    out.append(B64URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
                }
                if (has2) {
                    out.append(B64URL_ALPHABET[b2 and 0x3F])
                }
                i += 3
            }
            return out.toString()
        }

        fun base64UrlDecode(input: String): ByteArray {
            val clean = input.trim().trimEnd('=')
            if (clean.isEmpty()) return ByteArray(0)
            val rem = clean.length % 4
            require(rem != 1) { "Invalid base64url length" }
            val outLen = (clean.length / 4) * 3 + when (rem) {
                2 -> 1
                3 -> 2
                else -> 0
            }
            val out = ByteArray(outLen)
            var outPos = 0
            var i = 0
            while (i < clean.length) {
                val c0 = b64UrlIndex(clean[i])
                val c1 = b64UrlIndex(clean[i + 1])
                val has2 = i + 2 < clean.length
                val has3 = i + 3 < clean.length
                val c2 = if (has2) b64UrlIndex(clean[i + 2]) else 0
                val c3 = if (has3) b64UrlIndex(clean[i + 3]) else 0
                require(c0 >= 0 && c1 >= 0 && (!has2 || c2 >= 0) && (!has3 || c3 >= 0)) {
                    "Invalid base64url character"
                }
                out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                if (has2 && outPos < outLen) {
                    out[outPos++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
                }
                if (has3 && outPos < outLen) {
                    out[outPos++] = (((c2 and 0x03) shl 6) or c3).toByte()
                }
                i += 4
            }
            return out
        }

        private fun b64UrlIndex(c: Char): Int = when (c) {
            in 'A'..'Z' -> c - 'A'
            in 'a'..'z' -> c - 'a' + 26
            in '0'..'9' -> c - '0' + 52
            '-' -> 62
            '_' -> 63
            else -> -1
        }

        internal fun jsonEscape(value: String): String {
            val sb = StringBuilder(value.length + 8)
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch.code < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
            return sb.toString()
        }
    }
}
