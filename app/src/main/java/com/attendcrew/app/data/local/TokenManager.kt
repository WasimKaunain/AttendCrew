package com.attendcrew.app.data.local

import android.content.Context
import android.content.SharedPreferences

class TokenManager internal constructor(
    private val prefs: SharedPreferences,
    private val cipher: TokenCipher,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        cipher = AesGcmTokenCipher()
    )

    // ── Token ────────────────────────────────────────────────────────────────

    /**
     * Save token encrypted with Android Keystore-backed AES-GCM together with its expiry timestamp.
     * @param expiresInSeconds  lifetime of the token in seconds (default 7 days = 604800 s)
     */
    fun saveToken(token: String, expiresInSeconds: Long = 60L * 60 * 24 * 7) {
        synchronized(lock) {
            val encrypted = cipher.encrypt(token)
            val expiresAt = clock() + expiresInSeconds * 1_000L
            val committed = prefs.edit()
                .putString(KEY_ENCRYPTED_TOKEN, encrypted)
                .putLong(KEY_EXPIRES_AT, expiresAt)
                .remove(KEY_LEGACY_PLAINTEXT_TOKEN)
                .commit()
            if (!committed) {
                throw IllegalStateException("Failed to persist encrypted token")
            }
        }
    }

    fun getToken(): String? {
        synchronized(lock) {
            val encrypted = prefs.getString(KEY_ENCRYPTED_TOKEN, null)
            if (encrypted != null) {
                return try {
                    val decrypted = cipher.decrypt(encrypted)
                    if (prefs.contains(KEY_LEGACY_PLAINTEXT_TOKEN)) {
                        prefs.edit().remove(KEY_LEGACY_PLAINTEXT_TOKEN).commit()
                    }
                    decrypted
                } catch (_: TokenCryptoException) {
                    null
                }
            }

            val legacyToken = prefs.getString(KEY_LEGACY_PLAINTEXT_TOKEN, null) ?: return null
            return migrateLegacyToken(legacyToken)
        }
    }

    private fun migrateLegacyToken(legacyToken: String): String {
        return try {
            val encrypted = cipher.encrypt(legacyToken)
            val wroteEncrypted = prefs.edit()
                .putString(KEY_ENCRYPTED_TOKEN, encrypted)
                .commit()
            if (!wroteEncrypted) {
                return legacyToken
            }

            val persisted = prefs.getString(KEY_ENCRYPTED_TOKEN, null) ?: return legacyToken
            val verified = cipher.decrypt(persisted)
            if (verified == legacyToken) {
                prefs.edit().remove(KEY_LEGACY_PLAINTEXT_TOKEN).commit()
            }
            legacyToken
        } catch (_: TokenCryptoException) {
            // Preserve the existing authenticated session if Keystore encryption/verification fails.
            legacyToken
        } catch (_: Exception) {
            legacyToken
        }
    }

    /** Returns true if the stored token has passed its expiry time. */
    fun isTokenExpired(): Boolean {
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        return expiresAt == 0L || clock() >= expiresAt
    }

    /** Returns true if a token exists AND has not expired yet. */
    fun isLoggedIn(): Boolean = getToken() != null && !isTokenExpired()

    fun clearToken() {
        synchronized(lock) {
            prefs.edit()
                .remove(KEY_ENCRYPTED_TOKEN)
                .remove(KEY_LEGACY_PLAINTEXT_TOKEN)
                .remove(KEY_EXPIRES_AT)
                .commit()
        }
    }

    // ── User Name ─────────────────────────────────────────────────────────────

    fun saveUserName(name: String) {
        prefs.edit().putString(KEY_USER_NAME, name).apply()
    }

    fun getUserName(): String? = prefs.getString(KEY_USER_NAME, null)

    // ── Role ─────────────────────────────────────────────────────────────────

    fun saveRole(role: String) {
        prefs.edit().putString(KEY_ROLE, role).apply()
    }

    fun getRole(): String? = prefs.getString(KEY_ROLE, null)

    // ── Site ID ───────────────────────────────────────────────────────────────

    fun saveSiteId(siteId: String) {
        prefs.edit().putString(KEY_SITE_ID, siteId).apply()
    }

    fun getSiteId(): String? = prefs.getString(KEY_SITE_ID, null)

    // ── Site Name ─────────────────────────────────────────────────────────────

    fun saveSiteName(name: String) {
        prefs.edit().putString(KEY_SITE_NAME, name).apply()
    }

    fun getSiteName(): String? = prefs.getString(KEY_SITE_NAME, null)

    // ── Clear all ─────────────────────────────────────────────────────────────

    /** Clears all stored auth data (use on logout). */
    fun clearAll() {
        synchronized(lock) {
            prefs.edit().clear().commit()
        }
    }

    companion object {
        private const val PREFS_NAME = "auth_prefs"
        internal const val KEY_ENCRYPTED_TOKEN = "access_token_enc"
        internal const val KEY_LEGACY_PLAINTEXT_TOKEN = "access_token"
        internal const val KEY_EXPIRES_AT = "token_expires_at"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_ROLE = "role"
        private const val KEY_SITE_ID = "site_id"
        private const val KEY_SITE_NAME = "site_name"

        private val lock = Any()
    }
}
