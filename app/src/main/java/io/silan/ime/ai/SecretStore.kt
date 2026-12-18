package io.silan.ime.ai

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed secret storage built directly on Android Keystore (AES-256-GCM),
 * avoiding the deprecated Jetpack EncryptedSharedPreferences library.
 *
 * Stored format in private SharedPreferences: `v1:<base64(12-byte IV || ciphertext+16-byte tag)>`.
 * Any Keystore or tag corruption clears the broken entry and degrades cleanly to "unconfigured".
 */
class SecretStore internal constructor(
    private val storage: SecretStorage,
    private val cipher: SecretCipher,
) {
    @Volatile
    var lastOperationRecoveredFromCorruption: Boolean = false
        private set

    fun hasSecret(name: String): Boolean = !storage.getString(name).isNullOrBlank()

    fun writeSecret(name: String, rawValue: String): Boolean {
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty()) {
            clearSecret(name)
            return true
        }
        return try {
            val plaintext = trimmed.toByteArray(StandardCharsets.UTF_8)
            val envelope = cipher.encrypt(plaintext)
            val encoded = ENVELOPE_PREFIX + encodeBase64(envelope)
            storage.putString(name, encoded)
            lastOperationRecoveredFromCorruption = false
            true
        } catch (_: GeneralSecurityException) {
            handleCorruptKeystore(name = name, clearKeyAlias = true)
            false
        } catch (_: RuntimeException) {
            handleCorruptKeystore(name = name, clearKeyAlias = false)
            false
        }
    }

    fun readSecret(name: String): String? {
        val encoded = storage.getString(name)
        if (encoded.isNullOrBlank()) return null
        if (!encoded.startsWith(ENVELOPE_PREFIX)) {
            handleCorruptKeystore(name = name, clearKeyAlias = false)
            return null
        }
        return try {
            val payload = decodeBase64(encoded.substring(ENVELOPE_PREFIX.length))
            if (payload.size <= GCM_IV_LENGTH_BYTES + GCM_TAG_LENGTH_BYTES) {
                handleCorruptKeystore(name = name, clearKeyAlias = false)
                return null
            }
            val plaintext = cipher.decrypt(payload)
            val value = String(plaintext, StandardCharsets.UTF_8).trim()
            if (value.isEmpty()) {
                storage.remove(name)
                null
            } else {
                value
            }
        } catch (_: GeneralSecurityException) {
            handleCorruptKeystore(name = name, clearKeyAlias = true)
            null
        } catch (_: IllegalArgumentException) {
            handleCorruptKeystore(name = name, clearKeyAlias = false)
            null
        } catch (_: RuntimeException) {
            handleCorruptKeystore(name = name, clearKeyAlias = false)
            null
        }
    }

    fun clearSecret(name: String) {
        storage.remove(name)
        lastOperationRecoveredFromCorruption = false
    }

    fun hasApiKey(): Boolean = hasSecret(KEY_API_KEY)

    fun writeApiKey(rawKey: String): Boolean = writeSecret(KEY_API_KEY, rawKey)

    fun readApiKey(): String? = readSecret(KEY_API_KEY)

    fun clearApiKey() = clearSecret(KEY_API_KEY)

    fun hasSilanAccessToken(): Boolean = hasSecret(KEY_SILAN_ACCESS_TOKEN)

    fun writeSilanAccessToken(rawToken: String): Boolean =
        writeSecret(KEY_SILAN_ACCESS_TOKEN, rawToken)

    fun readSilanAccessToken(): String? = readSecret(KEY_SILAN_ACCESS_TOKEN)

    fun clearSilanAccessToken() = clearSecret(KEY_SILAN_ACCESS_TOKEN)

    fun hasSilanRefreshToken(): Boolean = hasSecret(KEY_SILAN_REFRESH_TOKEN)

    fun writeSilanRefreshToken(rawToken: String): Boolean =
        writeSecret(KEY_SILAN_REFRESH_TOKEN, rawToken)

    fun readSilanRefreshToken(): String? = readSecret(KEY_SILAN_REFRESH_TOKEN)

    fun clearSilanRefreshToken() = clearSecret(KEY_SILAN_REFRESH_TOKEN)

    private fun handleCorruptKeystore(name: String, clearKeyAlias: Boolean) {
        storage.remove(name)
        if (clearKeyAlias) {
            runCatching { cipher.resetKey() }
        }
        lastOperationRecoveredFromCorruption = true
    }

    override fun toString(): String =
        "SecretStore(hasKey=${hasApiKey()}, hasSilanToken=${hasSilanAccessToken()}, hasSilanRefreshToken=${hasSilanRefreshToken()})"

    companion object {
        internal const val PREFS_NAME = "silan_ime_secrets"
        internal const val KEY_API_KEY = "openai_api_key_v1"
        internal const val KEY_SILAN_ACCESS_TOKEN = "silan_access_token_v1"
        internal const val KEY_SILAN_REFRESH_TOKEN = "silan_refresh_token_v1"
        internal const val KEY_ALIAS = "silan_ime_ai_master_key"
        internal const val ENVELOPE_PREFIX = "v1:"
        internal const val GCM_IV_LENGTH_BYTES = 12
        internal const val GCM_TAG_LENGTH_BITS = 128
        internal const val GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8

        fun create(context: Context): SecretStore {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return SecretStore(
                storage = SharedPrefsSecretStorage(prefs),
                cipher = androidKeyStoreCipher(),
            )
        }

        internal fun androidKeyStoreCipher(): SecretCipher = AndroidKeyStoreCipher(KEY_ALIAS)

        internal fun encodeBase64(bytes: ByteArray): String =
            try {
                android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            } catch (_: RuntimeException) {
                rfc4648Encode(bytes)
            }

        internal fun decodeBase64(text: String): ByteArray =
            try {
                android.util.Base64.decode(text, android.util.Base64.NO_WRAP)
            } catch (_: RuntimeException) {
                rfc4648Decode(text)
            }

        private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        private fun rfc4648Encode(input: ByteArray): String {
            if (input.isEmpty()) return ""
            val out = StringBuilder(((input.size + 2) / 3) * 4)
            var i = 0
            while (i < input.size) {
                val b0 = input[i].toInt() and 0xFF
                val has1 = i + 1 < input.size
                val has2 = i + 2 < input.size
                val b1 = if (has1) input[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) input[i + 2].toInt() and 0xFF else 0
                out.append(B64_ALPHABET[b0 ushr 2])
                out.append(B64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                out.append(if (has1) B64_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
                out.append(if (has2) B64_ALPHABET[b2 and 0x3F] else '=')
                i += 3
            }
            return out.toString()
        }

        private fun rfc4648Decode(input: String): ByteArray {
            val clean = input.trim()
            if (clean.isEmpty()) return ByteArray(0)
            if (clean.length % 4 != 0) throw IllegalArgumentException("Invalid base64 length")
            val padding = when {
                clean.endsWith("==") -> 2
                clean.endsWith("=") -> 1
                else -> 0
            }
            val out = ByteArray((clean.length / 4) * 3 - padding)
            var outPos = 0
            var i = 0
            while (i < clean.length) {
                val c0 = b64Index(clean[i])
                val c1 = b64Index(clean[i + 1])
                val c2 = if (clean[i + 2] == '=') -1 else b64Index(clean[i + 2])
                val c3 = if (clean[i + 3] == '=') -1 else b64Index(clean[i + 3])
                if (c0 < 0 || c1 < 0 || (clean[i + 2] != '=' && c2 < 0) || (clean[i + 3] != '=' && c3 < 0)) {
                    throw IllegalArgumentException("Invalid base64 char")
                }
                out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                if (c2 >= 0 && outPos < out.size) {
                    out[outPos++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
                }
                if (c3 >= 0 && outPos < out.size) {
                    out[outPos++] = (((c2 and 0x03) shl 6) or c3).toByte()
                }
                i += 4
            }
            return out
        }

        private fun b64Index(c: Char): Int = when (c) {
            in 'A'..'Z' -> c - 'A'
            in 'a'..'z' -> c - 'a' + 26
            in '0'..'9' -> c - '0' + 52
            '+' -> 62
            '/' -> 63
            else -> -1
        }
    }
}

internal interface SecretStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

internal interface SecretCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(ivAndCiphertext: ByteArray): ByteArray
    fun resetKey()
}

private class SharedPrefsSecretStorage(
    private val prefs: SharedPreferences,
) : SecretStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

private class AndroidKeyStoreCipher(
    private val alias: String,
) : SecretCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        require(iv != null && iv.size == SecretStore.GCM_IV_LENGTH_BYTES) {
            "Unexpected GCM IV length"
        }
        val ciphertext = cipher.doFinal(plaintext)
        val out = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(ciphertext, 0, out, iv.size, ciphertext.size)
        return out
    }

    override fun decrypt(ivAndCiphertext: ByteArray): ByteArray {
        val iv = ivAndCiphertext.copyOfRange(0, SecretStore.GCM_IV_LENGTH_BYTES)
        val ciphertext = ivAndCiphertext.copyOfRange(SecretStore.GCM_IV_LENGTH_BYTES, ivAndCiphertext.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(SecretStore.GCM_TAG_LENGTH_BITS, iv),
        )
        return cipher.doFinal(ciphertext)
    }

    override fun resetKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(alias)) {
            keyStore.deleteEntry(alias)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
