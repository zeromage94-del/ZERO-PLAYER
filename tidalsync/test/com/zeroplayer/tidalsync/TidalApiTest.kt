package com.zeroplayer.tidalsync

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TidalApiTest {
    private class FakeTransport(
        private val handler: (HttpRequest) -> HttpResponse,
    ) : HttpTransport {
        val requests = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            requests += request
            return handler(request)
        }
    }

    private val tracksDoc =
        """
        {"data":[
          {"id":"111","type":"tracks",
           "attributes":{"title":"One More Time","isrc":"GBDUW0000059","duration":"PT5M20S","explicit":false,
                         "mediaTags":["LOSSLESS","HIRES_LOSSLESS"],"popularity":0.9,"version":null},
           "relationships":{"artists":{"data":[{"id":"a1","type":"artists"}]},
                            "albums":{"data":[{"id":"al1","type":"albums"}]}}}
        ],
         "included":[
          {"id":"a1","type":"artists","attributes":{"name":"Daft Punk","popularity":0.9}},
          {"id":"al1","type":"albums","attributes":{"title":"Discovery"}}
         ]}
        """.trimIndent()

    private fun catalog(transport: HttpTransport) =
        TidalCatalog(transport, tokenProvider = { "tok" }, minIntervalMs = 0, sleep = {})

    @Test
    fun parsesJsonApiTracks() {
        val t = JsonApi.parseTracks(kotlinx.serialization.json.Json.parseToJsonElement(tracksDoc)).single()
        assertEquals("111", t.id)
        assertEquals(listOf("Daft Punk"), t.artists)
        assertEquals("Discovery", t.album)
        assertEquals(320_000L, t.durationMs)
        assertEquals("Hi-Res FLAC", t.bestQuality)
        assertEquals(null, t.version)
    }

    @Test
    fun batchesIsrcLookupsAndSendsAuth() =
        runBlocking {
            val transport =
                FakeTransport { req ->
                    if (req.url.contains("GBDUW0000059")) HttpResponse(200, tracksDoc) else HttpResponse(200, """{"data":[]}""")
                }
            val isrcs = (1..45).map { "ISRC$it" } + "GBDUW0000059"
            val result = catalog(transport).tracksByIsrc(isrcs)
            assertEquals(3, transport.requests.size) // 46 ISRCs em lotes de 20
            assertTrue(transport.requests.all { it.headers["Authorization"] == "Bearer tok" })
            assertTrue(transport.requests.first().url.contains("filter%5Bisrc%5D=ISRC1"))
            assertEquals("111", result["GBDUW0000059"]?.single()?.id)
        }

    @Test
    fun retriesAfter429AndRefreshesOn401() =
        runBlocking {
            var calls = 0
            val refreshes = mutableListOf<Boolean>()
            val transport =
                FakeTransport {
                    calls++
                    when (calls) {
                        1 -> HttpResponse(429, "", mapOf("Retry-After" to "1"))
                        2 -> HttpResponse(401, "")
                        else -> HttpResponse(200, tracksDoc)
                    }
                }
            val slept = mutableListOf<Long>()
            val c =
                TidalCatalog(transport, tokenProvider = { force -> refreshes += force; "tok" }, minIntervalMs = 0, sleep = { slept += it })
            c.tracksByIsrc(listOf("GBDUW0000059"))
            assertEquals(3, calls)
            assertEquals(listOf(1_000L), slept)
            assertEquals(listOf(false, false, true), refreshes)
        }

    @Test
    fun createsPlaylistAndAddsInChunksOf20() =
        runBlocking {
            val transport =
                FakeTransport { req ->
                    if (req.url.contains("/relationships/items")) {
                        HttpResponse(200, "")
                    } else {
                        HttpResponse(201, """{"data":{"id":"pl-1","type":"playlists"}}""")
                    }
                }
            val converter = PlaylistConverter(catalog(transport))
            val matches =
                (1..45).map {
                    TrackMatch(
                        source = SourceTrack(position = it, title = "t$it", artists = listOf("a")),
                        status = MatchStatus.MATCHED,
                        method = MatchMethod.ISRC,
                        confidence = 1.0,
                        tidal = TidalTrack(id = "id$it", title = "t$it"),
                    )
                }
            val id = converter.createTidalPlaylist("Minha playlist", "Convertida", matches.reversed())
            assertEquals("pl-1", id)
            val itemCalls = transport.requests.filter { it.url.contains("/relationships/items") }
            assertEquals(3, itemCalls.size)
            assertTrue(itemCalls.first().body!!.contains("\"id\":\"id1\""))
            assertTrue(transport.requests.first().body!!.contains("\"accessType\":\"UNLISTED\""))
        }

    @Test
    fun pkceChallengeIsBase64UrlSha256() {
        // Valor conferido com: printf VERIFIER | openssl dgst -sha256 -binary | base64 (url-safe, sem '=')
        assertEquals(
            "w21N-s_eychR6iW47DtcS8q-clOQD2IkVcc-aPXlUpw",
            TidalAuth.codeChallenge("dBjftJeZ4CVP-mB92K9uhvUIGxCe4uAwSxfrkwahvDg"),
        )
    }

    @Test
    fun loginUrlAndTokenExchange() =
        runBlocking {
            val transport =
                FakeTransport {
                    HttpResponse(200, """{"access_token":"ACCESS-SECRET","refresh_token":"REFRESH-SECRET","expires_in":3600,"user_id":42}""")
                }
            val auth = TidalAuth("client", "zeroplayer://tidal-auth", transport, clock = { 1_000L })
            val session = auth.startLogin()
            assertTrue(session.authorizeUrl.startsWith("https://login.tidal.com/authorize?response_type=code"))
            assertTrue(session.authorizeUrl.contains("code_challenge_method=S256"))
            val tokens = auth.finishLogin(session, "CODE", session.state)
            assertEquals("ACCESS-SECRET", tokens.accessToken)
            assertEquals("42", tokens.userId)
            assertEquals(3_601_000L, tokens.expiresAtEpochMs)
            assertTrue(transport.requests.single().body!!.contains("code_verifier="))
            assertFalse(tokens.toString().contains("SECRET")) // não vaza tokens em logs
        }

    @Test(expected = TidalApiException::class)
    fun wrongStateIsRejected() {
        runBlocking {
            val auth = TidalAuth("client", "zeroplayer://tidal-auth", FakeTransport { HttpResponse(200, "{}") })
            auth.finishLogin(auth.startLogin(), "CODE", "outro")
        }
    }

    @Test
    fun converterFallsBackToSearchWithoutIsrc() =
        runBlocking {
            val transport =
                FakeTransport { req ->
                    when {
                        req.url.contains("/searchResults/") -> HttpResponse(200, """{"data":[{"id":"111","type":"tracks"}]}""")
                        else -> HttpResponse(200, tracksDoc)
                    }
                }
            val converter = PlaylistConverter(catalog(transport))
            val result =
                converter.match(
                    listOf(
                        SourceTrack(0, "One More Time", listOf("Daft Punk"), durationMs = 320_000, isrc = "GBDUW0000059"),
                        SourceTrack(1, "One More Time", listOf("Daft Punk"), durationMs = 321_000, isrc = null),
                    ),
                )
            assertEquals(MatchMethod.ISRC, result[0].method)
            assertEquals(MatchStatus.MATCHED, result[0].status)
            assertEquals(MatchMethod.SEARCH, result[1].method)
            assertEquals(MatchStatus.MATCHED, result[1].status)
        }
}
