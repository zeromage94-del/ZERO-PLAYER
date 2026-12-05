package com.zeroplayer.tidalsync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient(),
) : HttpTransport {
    override suspend fun execute(request: HttpRequest): HttpResponse =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(request.url)
            request.headers.forEach { (k, v) -> builder.header(k, v) }
            val body =
                request.body?.toRequestBody((request.contentType ?: "application/json").toMediaType())
            when (request.method.uppercase()) {
                "GET" -> builder.get()
                "DELETE" -> if (body != null) builder.delete(body) else builder.delete()
                else -> builder.method(request.method.uppercase(), body ?: ByteArray(0).toRequestBody(null))
            }
            client.newCall(builder.build()).execute().use { response ->
                HttpResponse(
                    code = response.code,
                    body = response.body.string(),
                    headers = response.headers.toMultimap().mapValues { it.value.joinToString(",") },
                )
            }
        }
}
