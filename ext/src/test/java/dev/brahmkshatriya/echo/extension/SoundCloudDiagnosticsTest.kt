package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.extension.SoundCloudDiagnostics.Stage
import dev.brahmkshatriya.echo.extension.SoundCloudDiagnostics.Outcome
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.CancellationException
import okhttp3.OkHttpClient
import okhttp3.EventListener
import okhttp3.Request
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

class SoundCloudDiagnosticsTest {
    @Test fun disabledAndResetDiscardOldObservations() {
        val d = SoundCloudDiagnostics()
        assertNull(d.begin(Stage.LOGIN, true))
        assertEquals("", d.report(false, Locale.ENGLISH))
        d.configure(true)
        val stale = d.begin(Stage.LOGIN, true)!!
        d.configure(false)
        d.configure(true)
        d.exchange(stale, 1)
        d.status(stale, 401)
        d.finish(stale, Outcome.HTTP_ERROR, 401, 1)
        val report = d.report(false, Locale.ENGLISH)
        assertTrue(report.contains("HTTP calls: 0"))
        assertTrue(report.contains("Recent events (0/200)"))
        assertFalse(report.contains("401"))
        d.reset()
        assertTrue(d.report(false, Locale.ENGLISH).contains("Active observations: 0"))
    }

    @Test fun reportsStatusTimingAndRetriesWithoutPrivateData() {
        var clock = 0L
        val d = SoundCloudDiagnostics { clock }
        d.configure(true)
        val ticket = d.begin(Stage.STREAM, true)!!
        d.exchange(ticket, 1)
        d.status(ticket, 302)
        d.exchange(ticket, 2)
        d.status(ticket, 429)
        clock = 123_000_000L
        d.finish(ticket, Outcome.HTTP_ERROR, 429, 2)
        val secret = "OAuth secret-token https://soundcloud.com/private?q=secret"
        try {
            d.observe(Stage.JSON_DECODE) { throw IllegalArgumentException(secret) }
        } catch (_: IllegalArgumentException) {}
        val report = d.report(true, Locale.ITALIAN)
        assertTrue(report.contains("HTTP calls: 1"))
        assertTrue(report.contains("HTTP / network errors: 1"))
        assertTrue(report.contains("Additional exchanges (retry/redirect): 1"))
        assertTrue(report.contains("HTTP 429"))
        assertTrue(report.contains("123ms"))
        assertTrue(report.contains("JSON_DECODE.ERROR"))
        assertFalse(report.contains(secret))
        assertFalse(report.contains("secret-token"))
        assertEquals(Outcome.TIMEOUT, d.errorType(SocketTimeoutException(secret)))
        assertEquals(Outcome.DNS, d.errorType(UnknownHostException(secret)))
    }

    @Test fun eventsAreBoundedAndCancellationPropagates() {
        val d = SoundCloudDiagnostics()
        d.configure(true)
        repeat(250) { d.observe(Stage.JSON_DECODE) { "data" } }
        try {
            d.observe(Stage.STREAM_RESOLVE) { throw CancellationException("private") }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {}
        val report = d.report(false, Locale.ENGLISH)
        assertTrue(report.contains("Recent events (200/200)"))
        assertTrue(report.contains("JSON_DECODE.OK: 250"))
        assertTrue(report.contains("STREAM_RESOLVE.CANCELLED"))
        assertFalse(report.contains("private"))
        assertTrue(report.contains("Active observations: 0"))
    }

    @Test fun httpListenerObservesActualRedirectAndFinalStatus() {
        val d = SoundCloudDiagnostics()
        d.configure(true)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/done")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/done") { exchange ->
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("ok".toByteArray()) }
            exchange.close()
        }
        server.createContext("/limit") { exchange ->
            exchange.sendResponseHeaders(429, -1)
            exchange.close()
        }
        server.start()
        val client = OkHttpClient.Builder().eventListenerFactory {
            val ticket = d.begin(Stage.SEARCH_TRACKS, true)
            if (ticket == null) EventListener.NONE else SoundCloudHttpDiagnostics(d, ticket)
        }.build()
        try {
            val root = "http://127.0.0.1:${server.address.port}"
            client.newCall(Request.Builder().url("$root/redirect?secret=private").build()).execute().use {
                assertEquals(200, it.code)
                assertEquals("ok", it.body!!.string())
            }
            client.newCall(Request.Builder().url("$root/limit").build()).execute().use { assertEquals(429, it.code) }
            val report = d.report(false, Locale.ENGLISH)
            assertTrue(report.contains("HTTP calls: 2"))
            assertTrue(report.contains("Successful requests: 1"))
            assertTrue(report.contains("HTTP / network errors: 1"))
            assertTrue(report.contains("HTTP exchanges: 3"))
            assertTrue(report.contains("Additional exchanges (retry/redirect): 1"))
            assertTrue(report.contains("302: 1"))
            assertTrue(report.contains("429: 1"))
            assertTrue(report.contains("Active observations: 0"))
            assertFalse(report.contains("secret=private"))
            assertFalse(report.contains("127.0.0.1"))
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            server.stop(0)
        }
    }
}
