package com.zeroplayer.tidalsync

import java.net.URLEncoder

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val contentType: String? = null,
)

data class HttpResponse(
    val code: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    val isSuccessful: Boolean get() = code in 200..299

    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/** Transporte HTTP substituível (os testes usam um falso; o app usa OkHttp). */
fun interface HttpTransport {
    suspend fun execute(request: HttpRequest): HttpResponse
}

internal fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun formBody(vararg pairs: Pair<String, String>): String = pairs.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }

class TidalApiException(
    val code: Int,
    message: String,
) : Exception(message)
