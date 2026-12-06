package com.zeroplayer.tidalsync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Ajuda de login do TIDAL: transforma os códigos de erro OAuth em instruções do que corrigir
 * e limpa o Client ID colado pelo usuário. Funções puras, testáveis sem Android.
 */
object LoginHelp {
    const val REDIRECT_HINT = "zeroplayer://tidal-auth"

    /** Mensagem em português para um erro OAuth (`error` + `error_description`). */
    fun friendlyError(
        error: String?,
        description: String? = null,
        httpCode: Int? = null,
    ): String {
        val code = error?.trim()?.lowercase().orEmpty()
        val desc = description?.trim().orEmpty()
        val descLower = desc.lowercase()
        return when {
            code == "invalid_client" || code == "unauthorized_client" ->
                "O TIDAL não reconheceu esse Client ID. Confira se copiou o Client ID do seu app em developer.tidal.com (sem espaços)."
            code == "redirect_uri_mismatch" || "redirect" in descLower ->
                "A Redirect URI não está cadastrada no seu app TIDAL. Toque em Copiar e adicione $REDIRECT_HINT em Redirect URIs."
            code == "invalid_scope" || "scope" in descLower ->
                "Faltam permissões no seu app TIDAL. Marque os escopos playlists.read e playlists.write e tente de novo."
            code == "access_denied" ->
                "Login cancelado ou permissão negada no TIDAL."
            code == "invalid_grant" ->
                "O código de login expirou ou já foi usado. Toque em Entrar no TIDAL de novo."
            code.isNotEmpty() || desc.isNotEmpty() ->
                "Falha no login do TIDAL" + (httpCode?.let { " (HTTP $it)" } ?: "") + ": " + desc.ifEmpty { code }
            httpCode != null -> "Falha no login do TIDAL (HTTP $httpCode)."
            else -> "Login do TIDAL cancelado."
        }
    }

    /** Lê `error`/`error_description` de um corpo JSON de erro OAuth (ou devolve nulos). */
    fun parseErrorBody(body: String?): Pair<String?, String?> {
        if (body.isNullOrBlank()) return null to null
        return runCatching {
            val obj = Json.parseToJsonElement(body) as? JsonObject ?: return null to null
            val err = obj["error"]?.jsonPrimitive?.content
            val desc = (obj["error_description"] ?: obj["userMessage"] ?: obj["description"])?.jsonPrimitive?.content
            err to desc
        }.getOrDefault(null to null)
    }

    private val CLIENT_ID_PARAM = Regex("""client_id=([A-Za-z0-9._\-]+)""")
    private val TOKEN = Regex("""[A-Za-z0-9._\-]{8,}""")

    /**
     * Normaliza o Client ID colado: aceita o ID puro, uma URL com `client_id=...` ou um texto
     * como "Client ID: abc123". Remove espaços e aspas. Devolve o texto aparado se não achar nada.
     */
    fun normalizeClientId(raw: String): String {
        val text = raw.trim().trim('"', '\'', '`')
        CLIENT_ID_PARAM.find(text)?.let { return it.groupValues[1] }
        if (text.contains(':') && !text.contains("://")) {
            val after = text.substringAfterLast(':').trim().trim('"', '\'', '`')
            TOKEN.find(after)?.let { if (it.value == after) return after }
        }
        return text.replace(Regex("""\s+"""), "")
    }
}
