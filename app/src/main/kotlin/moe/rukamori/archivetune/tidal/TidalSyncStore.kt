/*
 * Zero Player (2026) | Spotify -> TIDAL conversion via the official TIDAL API
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.tidal

import android.content.Context
import com.zeroplayer.tidalsync.PkceSession
import com.zeroplayer.tidalsync.TidalTokens
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Guarda o Client ID do app TIDAL do usuário, os tokens e o login em andamento.
 * Fica no armazenamento privado do app e fora do backup (ver res/xml/backup_rules.xml).
 */
@Singleton
class TidalSyncStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        var clientId: String
            get() = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
            set(value) = prefs.edit().putString(KEY_CLIENT_ID, value.trim()).apply()

        var tokens: TidalTokens?
            get() {
                val access = prefs.getString(KEY_ACCESS, null) ?: return null
                return TidalTokens(
                    accessToken = access,
                    refreshToken = prefs.getString(KEY_REFRESH, null),
                    expiresAtEpochMs = prefs.getLong(KEY_EXPIRES, 0L),
                    userId = prefs.getString(KEY_USER, null),
                    scope = prefs.getString(KEY_SCOPE, null),
                )
            }
            set(value) {
                val editor = prefs.edit()
                if (value == null) {
                    editor.remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_EXPIRES).remove(KEY_USER).remove(KEY_SCOPE)
                } else {
                    editor
                        .putString(KEY_ACCESS, value.accessToken)
                        .putString(KEY_REFRESH, value.refreshToken)
                        .putLong(KEY_EXPIRES, value.expiresAtEpochMs)
                        .putString(KEY_USER, value.userId)
                        .putString(KEY_SCOPE, value.scope)
                }
                editor.apply()
            }

        var pendingLogin: PkceSession?
            get() {
                val verifier = prefs.getString(KEY_PKCE_VERIFIER, null) ?: return null
                val state = prefs.getString(KEY_PKCE_STATE, null) ?: return null
                return PkceSession(verifier, state, prefs.getString(KEY_PKCE_URL, "").orEmpty())
            }
            set(value) {
                val editor = prefs.edit()
                if (value == null) {
                    editor.remove(KEY_PKCE_VERIFIER).remove(KEY_PKCE_STATE).remove(KEY_PKCE_URL)
                } else {
                    editor
                        .putString(KEY_PKCE_VERIFIER, value.codeVerifier)
                        .putString(KEY_PKCE_STATE, value.state)
                        .putString(KEY_PKCE_URL, value.authorizeUrl)
                }
                editor.apply()
            }

        companion object {
            const val PREFS = "tidal_sync"
            private const val KEY_CLIENT_ID = "client_id"
            private const val KEY_ACCESS = "access_token"
            private const val KEY_REFRESH = "refresh_token"
            private const val KEY_EXPIRES = "expires_at"
            private const val KEY_USER = "user_id"
            private const val KEY_SCOPE = "scope"
            private const val KEY_PKCE_VERIFIER = "pkce_verifier"
            private const val KEY_PKCE_STATE = "pkce_state"
            private const val KEY_PKCE_URL = "pkce_url"
        }
    }
