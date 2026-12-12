package com.attendcrew.app.data.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class TokenCryptoException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

internal interface TokenCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): String
}

internal interface KeyProvider {
    fun getOrCreateKey(): SecretKey
    fun getExistingKey(): SecretKey?
}

internal class AndroidKeystoreKeyProvider(
    private val alias: String = DEFAULT_KEY_ALIAS
) : KeyProvider {

    override fun getExistingKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (!keyStore.containsAlias(alias)) {
                null
            } else {
                keyStore.getKey(alias, null) as? SecretKey
            }
        } catch (e: GeneralSecurityException) {
            throw TokenCryptoException("Unable to access Keystore key", e)
        } catch (e: Exception) {
            throw TokenCryptoException("Unexpected Keystore failure", e)
        }
    }

    override fun getOrCreateKey(): SecretKey {
        getExistingKey()?.let { return it }
        return try {
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE
            )
            val spec = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGenerator.init(spec)
            keyGenerator.generateKey()
        } catch (e: GeneralSecurityException) {
            throw TokenCryptoException("Unable to generate Keystore key", e)
        } catch (e: Exception) {
            throw TokenCryptoException("Unexpected Keystore key generation failure", e)
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "com.attendcrew.app.auth_token_key"
        private const val AES_KEY_SIZE_BITS = 256
    }
}

internal class AesGcmTokenCipher(
    private val keyProvider: KeyProvider = AndroidKeystoreKeyProvider(),
    private val encodeBase64: (ByteArray) -> String = { bytes ->
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    },
    private val decodeBase64: (String) -> ByteArray = { value ->
        Base64.decode(value, Base64.NO_WRAP)
    }
) : TokenCipher {

    override fun encrypt(plaintext: String): String {
        return try {
            val key = keyProvider.getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            if (iv == null || iv.size != GCM_IV_LENGTH_BYTES) {
                throw TokenCryptoException("Invalid GCM IV generated")
            }
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            "$VERSION_PREFIX:${encodeBase64(iv)}:${encodeBase64(ciphertext)}"
        } catch (e: TokenCryptoException) {
            throw e
        } catch (e: GeneralSecurityException) {
            throw TokenCryptoException("Token encryption failed", e)
        } catch (e: Exception) {
            throw TokenCryptoException("Unexpected token encryption failure", e)
        }
    }

    override fun decrypt(encoded: String): String {
        val parts = encoded.split(":", limit = 3)
        if (parts.size != 3 || parts[0] != VERSION_PREFIX || parts[1].isEmpty() || parts[2].isEmpty()) {
            throw TokenCryptoException("Malformed encrypted token payload")
        }
        return try {
            val iv = decodeBase64(parts[1])
            if (iv.size != GCM_IV_LENGTH_BYTES) {
                throw TokenCryptoException("Invalid GCM IV length")
            }
            val ciphertext = decodeBase64(parts[2])
            if (ciphertext.isEmpty()) {
                throw TokenCryptoException("Empty encrypted token payload")
            }
            val key = keyProvider.getExistingKey()
                ?: throw TokenCryptoException("Encryption key is missing")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            val plaintextBytes = cipher.doFinal(ciphertext)
            String(plaintextBytes, Charsets.UTF_8)
        } catch (e: TokenCryptoException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw TokenCryptoException("Invalid Base64 in encrypted token", e)
        } catch (e: GeneralSecurityException) {
            throw TokenCryptoException("Token decryption failed", e)
        } catch (e: Exception) {
            throw TokenCryptoException("Unexpected token decryption failure", e)
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val VERSION_PREFIX = "v1"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
    }
}
