package com.zeroplayer.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.awt.Desktop
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder

/**
 * Recebe o redirecionamento do login oficial do TIDAL em http://127.0.0.1:PORT/callback.
 * Cadastre exatamente [REDIRECT_URI] no app em developer.tidal.com.
 */
object LoopbackLogin {
    const val PORT = 53682
    const val REDIRECT_URI = "http://127.0.0.1:$PORT/callback"

    data class Result(
        val code: String,
        val state: String?,
    )

    suspend fun open(authorizeUrl: String): Result {
        val deferred = CompletableDeferred<Result>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 0)
        server.createContext("/callback") { exchange ->
            val query = parseQuery(exchange.requestURI.rawQuery.orEmpty())
            val code = query["code"]
            val message =
                if (code != null) {
                    deferred.complete(Result(code, query["state"]))
                    "Login concluído. Pode fechar esta aba e voltar ao Zero Player."
                } else {
                    deferred.completeExceptionally(IllegalStateException(query["error_description"] ?: query["error"] ?: "Login cancelado."))
                    "Login não concluído. Volte ao Zero Player e tente de novo."
                }
            val bytes = "<html><body style=\"font-family:sans-serif;background:#000;color:#d4af37;padding:48px\"><h2>$message</h2></body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(authorizeUrl))
            } else {
                throw IllegalStateException("Não foi possível abrir o navegador.")
            }
            return withTimeout(5 * 60_000L) { deferred.await() }
        } finally {
            server.stop(0)
        }
    }

    private fun parseQuery(raw: String): Map<String, String> =
        raw.split("&").filter { it.contains("=") }.associate {
            val (k, v) = it.split("=", limit = 2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }
}
