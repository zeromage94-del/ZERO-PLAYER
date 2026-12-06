package com.zeroplayer.tidalsync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Tokens do usuário. Guarde-os com armazenamento seguro; nunca em log. */
data class TidalTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtEpochMs: Long,
    val userId: String? = null,
    val scope: String? = null,
) {
    fun isExpired(
        nowMs: Long = System.currentTimeMillis(),
        marginMs: Long = 60_000,
    ): Boolean = nowMs + marginMs >= expiresAtEpochMs

    override fun toString(): String = "TidalTokens(userId=$userId, expiresAt=$expiresAtEpochMs, scope=$scope)"
}

/** Dados do pedido de login em andamento (guardar até o retorno do navegador). */
data class PkceSession(
    val codeVerifier: String,
    val state: String,
    val authorizeUrl: String,
)

/**
 * Login oficial do TIDAL (OAuth 2.1 Authorization Code + PKCE).
 *
 * O [clientId] é o do aplicativo que o próprio usuário registra em developer.tidal.com,
 * com [redirectUri] cadastrado lá (o app usa "zeroplayer://tidal-auth").
 */
class TidalAuth(
    private val clientId: String,
    private val redirectUri: String,
    private val transport: HttpTransport,
    private val scopes: List<String> = DEFAULT_SCOPES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun startLogin(random: SecureRandom = SecureRandom()): PkceSession {
        val verifier = randomUrlSafe(random, 64)
        val state = randomUrlSafe(random, 16)
        val url =
            buildString {
                append(AUTHORIZE_URL)
                append("?response_type=code")
                append("&client_id=").append(urlEncode(clientId))
                append("&redirect_uri=").append(urlEncode(redirectUri))
                append("&scope=").append(urlEncode(scopes.joinToString(" ")))
                append("&code_challenge_method=S256")
                append("&code_challenge=").append(codeChallenge(verifier))
                append("&state=").append(urlEncode(state))
            }
        return PkceSession(verifier, state, url)
    }

    /** Troca o código recebido no redirecionamento por tokens. */
    suspend fun finishLogin(
        session: PkceSession,
        returnedCode: String,
        returnedState: String?,
    ): TidalTokens {
        if (returnedState != session.state) throw TidalApiException(400, "Resposta de login inválida (state não confere).")
        return requestToken(
            formBody(
                "grant_type" to "authorization_code",
                "client_id" to clientId,
                "code" to returnedCode,
                "redirect_uri" to redirectUri,
                "code_verifier" to session.codeVerifier,
            ),
            previousRefresh = null,
        )
    }

    suspend fun refresh(tokens: TidalTokens): TidalTokens {
        val refresh = tokens.refreshToken ?: throw TidalApiException(401, "Sessão do TIDAL expirada. Conecte de novo.")
        return requestToken(
            formBody(
                "grant_type" to "refresh_token",
                "client_id" to clientId,
                "refresh_token" to refresh,
            ),
            previousRefresh = refresh,
        ).let { if (it.userId == null) it.copy(userId = tokens.userId) else it }
    }

    private suspend fun requestToken(
        body: String,
        previousRefresh: String?,
    ): TidalTokens {
        val response =
            transport.execute(
                HttpRequest(
                    method = "POST",
                    url = TOKEN_URL,
                    headers = mapOf("Accept" to "application/json"),
                    body = body,
                    contentType = "application/x-www-form-urlencoded",
                ),
            )
        if (!response.isSuccessful) {
            val (err, desc) = LoginHelp.parseErrorBody(response.body)
            throw TidalApiException(response.code, LoginHelp.friendlyError(err, desc, response.code))
        }
        return parseTokens(response.body, previousRefresh, clock())
    }

    companion object {
        const val AUTHORIZE_URL = "https://login.tidal.com/authorize"
        const val TOKEN_URL = "https://auth.tidal.com/v1/oauth2/token"
        val DEFAULT_SCOPES = listOf("user.read", "playlists.read", "playlists.write")

        internal fun codeChallenge(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        private fun randomUrlSafe(
            random: SecureRandom,
            bytes: Int,
        ): String {
            val buf = ByteArray(bytes)
            random.nextBytes(buf)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
        }

        internal fun parseTokens(
            json: String,
            previousRefresh: String?,
            nowMs: Long,
        ): TidalTokens {
            val obj: JsonObject = Json.parseToJsonElement(json).jsonObject
            val access =
                obj["access_token"]?.jsonPrimitive?.content
                    ?: throw TidalApiException(500, "Resposta de login do TIDAL sem access_token.")
            val expiresIn = obj["expires_in"]?.jsonPrimitive?.longOrNull ?: 3_600L
            return TidalTokens(
                accessToken = access,
                refreshToken = obj["refresh_token"]?.jsonPrimitive?.content ?: previousRefresh,
                expiresAtEpochMs = nowMs + expiresIn * 1_000,
                userId = obj["user_id"]?.jsonPrimitive?.content,
                scope = obj["scope"]?.jsonPrimitive?.content,
            )
        }
    }
}
