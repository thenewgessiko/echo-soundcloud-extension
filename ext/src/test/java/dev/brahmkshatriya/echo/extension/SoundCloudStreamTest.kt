package dev.brahmkshatriya.echo.extension

import com.sun.net.httpserver.HttpServer
import dev.brahmkshatriya.echo.common.models.Streamable
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress

class SoundCloudStreamTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun prefersProgressiveThenMp4HlsOverLegacyMpegUrl() {
        val realTrack = json.parseToJsonElement(
            """
            [
              {"url":"https://api/media/one/stream/hls","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}},
              {"url":"https://api/media/two/stream/hls","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}},
              {"url":"https://api/media/three/stream/hls","format":{"protocol":"hls","mime_type":"audio/mpegurl"}}
            ]
            """.trimIndent()
        ).let { it as kotlinx.serialization.json.JsonArray }
        assertEquals("https://api/media/one/stream/hls", pickStreamUrl(realTrack))

        val withProgressive = json.parseToJsonElement(
            """
            [
              {"url":"https://api/media/hls/stream/hls","format":{"protocol":"hls","mime_type":"audio/mp4"}},
              {"url":"https://api/media/prog/stream/progressive","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}
            ]
            """.trimIndent()
        ) as kotlinx.serialization.json.JsonArray
        assertEquals("https://api/media/prog/stream/progressive", pickStreamUrl(withProgressive))

        val onlyInvalid = json.parseToJsonElement(
            """
            [
              {"url":null,"format":{"protocol":"progressive"}},
              {"format":{"protocol":"hls"}}
            ]
            """.trimIndent()
        ) as kotlinx.serialization.json.JsonArray
        assertNull(pickStreamUrl(onlyInvalid))
        assertNull(pickStreamUrl(null))
    }

    @Test fun streamChoiceUsesRealFormatName() {
        val mp4Hls = json.parseToJsonElement(
            """
            [
              {"url":"https://api/media/one/stream/hls","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}}
            ]
            """.trimIndent()
        ) as kotlinx.serialization.json.JsonArray
        assertEquals("SoundCloud AAC (HLS)", pickStream(mp4Hls)!!.title)

        val progressive = json.parseToJsonElement(
            """
            [
              {"url":"https://api/media/prog/stream/progressive","format":{"protocol":"progressive","mime_type":"audio/mpeg"}}
            ]
            """.trimIndent()
        ) as kotlinx.serialization.json.JsonArray
        assertEquals("SoundCloud MP3", pickStream(progressive)!!.title)

        val legacyHls = json.parseToJsonElement(
            """
            [
              {"url":"https://api/media/legacy/stream/hls","format":{"protocol":"hls","mime_type":"audio/mpegurl"}}
            ]
            """.trimIndent()
        ) as kotlinx.serialization.json.JsonArray
        assertEquals("SoundCloud HLS", pickStream(legacyHls)!!.title)
        assertEquals("SoundCloud", streamTitle("other", "audio/ogg"))
    }

    @Test fun missingUrlReturnsClearErrorInsteadOfNullPointer() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/stream/hls") { exchange ->
            val body = "{}".toByteArray()
            exchange.sendResponseHeaders(404, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/ok/stream/hls") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
            val ok = query.contains("client_id=test-client") && query.contains("secret_token=keep")
            val body = if (ok) """{"url":"http://127.0.0.1:${server.address.port}/playlist.m3u8"}""".toByteArray()
            else "{}".toByteArray()
            exchange.sendResponseHeaders(if (ok) 200 else 400, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val extension = SoundCloudExtension()
        val settings = MockedSettings()
        settings.putString("client_id", "test-client")
        extension.setSettings(settings)
        try {
            val root = "http://127.0.0.1:${server.address.port}"
            val broken = Streamable.server(id = "$root/stream/hls", quality = 0)
            val error = try {
                extension.loadStreamableMedia(broken, false)
                null
            } catch (e: IllegalStateException) {
                e
            }
            assertNotNull("Expected IllegalStateException", error)
            assertTrue(error!!.message!!.contains("HTTP 404"))

            val working = Streamable.server(id = "$root/ok/stream/hls?secret_token=keep", quality = 0)
            val media = extension.loadStreamableMedia(working, false) as Streamable.Media.Server
            val source = media.sources.single() as Streamable.Source.Http
            assertEquals("$root/playlist.m3u8", source.request.url)
            assertEquals(Streamable.SourceType.HLS, source.type)
        } finally {
            server.stop(0)
        }
    }
}
