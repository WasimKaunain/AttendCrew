package com.attendcrew.app.data.local

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class TokenManagerTest {

    private class InMemoryKeyProvider(
        var key: SecretKey? = generateAes256Key(),
        var failGetOrCreate: Boolean = false,
        var failGetExisting: Boolean = false
    ) : KeyProvider {
        override fun getOrCreateKey(): SecretKey {
            if (failGetOrCreate) throw TokenCryptoException("Simulated Keystore create failure")
            return key ?: generateAes256Key().also { key = it }
        }

        override fun getExistingKey(): SecretKey? {
            if (failGetExisting) throw TokenCryptoException("Simulated Keystore read failure")
            return key
        }

        companion object {
            fun generateAes256Key(): SecretKey {
                val generator = KeyGenerator.getInstance("AES")
                generator.init(256)
                return generator.generateKey()
            }
        }
    }

    private class InMemorySharedPreferences(
        var failNextCommit: Boolean = false
    ) : SharedPreferences {
        val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) {
                    if (value == null) removals.add(key) else pending[key] = value
                }
                return this
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) removals.add(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                return this
            }

            override fun commit(): Boolean {
                if (failNextCommit) {
                    failNextCommit = false
                    return false
                }
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) {
                    data.clear()
                }
                for (k in removals) {
                    data.remove(k)
                }
                for ((k, v) in pending) {
                    data[k] = v
                }
            }
        }
    }

    private fun jvmCipher(keyProvider: KeyProvider): AesGcmTokenCipher {
        return AesGcmTokenCipher(
            keyProvider = keyProvider,
            encodeBase64 = { Base64.getEncoder().encodeToString(it) },
            decodeBase64 = { Base64.getDecoder().decode(it) }
        )
    }

    @Test
    fun `initial token storage encrypts jwt and retrieves original value`() {
        val prefs = InMemorySharedPreferences()
        val keyProvider = InMemoryKeyProvider()
        val tokenManager = TokenManager(prefs, jvmCipher(keyProvider), clock = { 1_000_000L })

        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1MSJ9.sig"
        tokenManager.saveToken(jwt, expiresInSeconds = 3600)

        val storedEncrypted = prefs.getString(TokenManager.KEY_ENCRYPTED_TOKEN, null)
        assertNotNull(storedEncrypted)
        assertTrue(storedEncrypted!!.startsWith("v1:"))
        assertFalse(storedEncrypted.contains(jwt))
        assertNull(prefs.getString(TokenManager.KEY_LEGACY_PLAINTEXT_TOKEN, null))
        assertEquals(jwt, tokenManager.getToken())
        assertTrue(tokenManager.isLoggedIn())
        assertFalse(tokenManager.isTokenExpired())
    }

    @Test
    fun `encrypted token persists across application restart`() {
        val prefs = InMemorySharedPreferences()
        val keyProvider = InMemoryKeyProvider()
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJyZXN0YXJ0In0.sig"

        val firstSession = TokenManager(prefs, jvmCipher(keyProvider), clock = { 10_000L })
        firstSession.saveToken(jwt, expiresInSeconds = 3600)
        firstSession.saveRole("site_incharge")
        firstSession.saveSiteId("site-1")

        // Simulate app restart with a fresh TokenManager using the same prefs & Keystore key
        val restartedSession = TokenManager(prefs, jvmCipher(keyProvider), clock = { 20_000L })
        assertEquals(jwt, restartedSession.getToken())
        assertTrue(restartedSession.isLoggedIn())
        assertEquals("site_incharge", restartedSession.getRole())
        assertEquals("site-1", restartedSession.getSiteId())
    }

    @Test
    fun `legacy plaintext token is migrated safely and plaintext is removed after verification`() {
        val prefs = InMemorySharedPreferences()
        val keyProvider = InMemoryKeyProvider()
        val legacyJwt = "legacy.jwt.token"
        prefs.edit()
            .putString(TokenManager.KEY_LEGACY_PLAINTEXT_TOKEN, legacyJwt)
            .putLong(TokenManager.KEY_EXPIRES_AT, 50_000L)
            .commit()

        val tokenManager = TokenManager(prefs, jvmCipher(keyProvider), clock = { 10_000L })
        assertEquals(legacyJwt, tokenManager.getToken())
        assertTrue(tokenManager.isLoggedIn())

        // Plaintext key removed only after encrypted key was written and verified
        assertNull(prefs.getString(TokenManager.KEY_LEGACY_PLAINTEXT_TOKEN, null))
        val encrypted = prefs.getString(TokenManager.KEY_ENCRYPTED_TOKEN, null)
        assertNotNull(encrypted)
        assertNotEquals(legacyJwt, encrypted)

        // Subsequent reads continue working from encrypted storage
        assertEquals(legacyJwt, tokenManager.getToken())
    }

    @Test
    fun `migration failure preserves legacy plaintext token without premature deletion`() {
        val prefs = InMemorySharedPreferences()
        val keyProvider = InMemoryKeyProvider(failGetOrCreate = true)
        val legacyJwt = "legacy.jwt.still.valid"
        prefs.edit()
            .putString(TokenManager.KEY_LEGACY_PLAINTEXT_TOKEN, legacyJwt)
            .putLong(TokenManager.KEY_EXPIRES_AT, 50_000L)
            .commit()

        val tokenManager = TokenManager(prefs, jvmCipher(keyProvider), clock = { 10_000L })
        assertEquals(legacyJwt, tokenManager.getToken())
        assertEquals(legacyJwt, prefs.getString(TokenManager.KEY_LEGACY_PLAINTEXT_TOKEN, null))
        assertNull(prefs.getString(TokenManager.KEY_ENCRYPTED_TOKEN, null))
    }

    @Test
    fun `migration verification failure preserves legacy plaintext token`() {
        val prefs = InMemorySharedPreferences()
        val legacyJwt = "legacy.jwt.verify.fail"
        prefs.edit()
            .putString(TokenManager.KEY_LEGACY_PLAINTEXT_TOKEN, legacyJwt)
            .putLong(TokenManager.KEY_EXPIRES_AT, 50_000L)
            .commit()

        val brokenVerifyCipher = object : TokenCipher {
            override fun encrypt(plaintext: String): String = "v1:fake:cipher"
            override fun decrypt(encoded: String): String = throw TokenCryptoException("Read-back failed")
        }

        val tokenManager = TokenManager(prefs, brokenVerifyCipher, clock = { 10_000L })
        assertEquals(legacyJwt, tokenManager.getToken())
        // Plaintext must NOT be deleted when read-back verification fails
        assertEquals(legacyJwt, prefs.getString(TokenManager.KEY_LEGACY_PLAINTEXT_TOKEN, null))
    }

    @Test
    fun `logout clearToken and clearAll wipe encrypted token and metadata`() {
        val prefs = InMemorySharedPreferences()
        val keyProvider = InMemoryKeyProvider()
        val tokenManager = TokenManager(prefs, jvmCipher(keyProvider), clock = { 10_000L })

        tokenManager.saveToken("jwt.to.clear", expiresInSeconds = 3600)
        tokenManager.saveUserName("Supervisor")
        tokenManager.saveRole("site_incharge")
        tokenManager.saveSiteId("site-42")
        tokenManager.saveSiteName("Main Site")

        tokenManager.clearToken()
        assertNull(tokenManager.getToken())
        assertFalse(tokenManager.isLoggedIn())
        assertNull(prefs.getString(TokenManager.KEY_ENCRYPTED_TOKEN, null))

        tokenManager.saveToken("jwt.to.clear.all", expiresInSeconds = 3600)
        tokenManager.clearAll()
        assertNull(tokenManager.getToken())
        assertNull(tokenManager.getUserName())
        assertNull(tokenManager.getRole())
        assertNull(tokenManager.getSiteId())
        assertNull(tokenManager.getSiteName())
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun `missing or invalidated encryption key fails safely without crash`() {
        val prefs = InMemorySharedPreferences()
        val keyProvider = InMemoryKeyProvider()
        val tokenManager = TokenManager(prefs, jvmCipher(keyProvider), clock = { 10_000L })

        tokenManager.saveToken("jwt.before.key.loss", expiresInSeconds = 3600)
        assertEquals("jwt.before.key.loss", tokenManager.getToken())

        // Simulate missing Keystore key
        keyProvider.key = null
        assertNull(tokenManager.getToken())
        assertFalse(tokenManager.isLoggedIn())

        // Simulate invalidated / mismatched Keystore key
        keyProvider.key = InMemoryKeyProvider.generateAes256Key()
        assertNull(tokenManager.getToken())
        assertFalse(tokenManager.isLoggedIn())

        // Re-login after key loss/invalidation works cleanly with new key
        tokenManager.saveToken("jwt.after.relogin", expiresInSeconds = 3600)
        assertEquals("jwt.after.relogin", tokenManager.getToken())
        assertTrue(tokenManager.isLoggedIn())
    }

    @Test
    fun `expired token reports expired and not logged in`() {
        var now = 100_000L
        val prefs = InMemorySharedPreferences()
        val keyProvider = InMemoryKeyProvider()
        val tokenManager = TokenManager(prefs, jvmCipher(keyProvider), clock = { now })

        tokenManager.saveToken("jwt.expiring", expiresInSeconds = 60)
        assertFalse(tokenManager.isTokenExpired())
        assertTrue(tokenManager.isLoggedIn())

        now = 160_000L
        assertTrue(tokenManager.isTokenExpired())
        assertFalse(tokenManager.isLoggedIn())
    }
}
