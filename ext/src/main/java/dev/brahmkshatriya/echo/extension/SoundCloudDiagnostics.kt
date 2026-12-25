package dev.brahmkshatriya.echo.extension

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException

/** Per-extension, opt-in and bounded. Only fixed labels and numeric metrics enter the report. */
internal class SoundCloudDiagnostics(private val clock: () -> Long = System::nanoTime) {
    companion object {
        const val VERSION = "v1.0.0-dev.1"
        const val LIMIT = 200
    }
    enum class Stage {
        CLIENT_PAGE, CLIENT_SCRIPT, LOGIN, HOME_HISTORY, HOME_STREAM, HOME_CHARTS,
        LIBRARY_LIKES, LIBRARY_PLAYLISTS, SEARCH_SUGGESTIONS, SEARCH_TRACKS,
        SEARCH_PLAYLISTS, SEARCH_USERS, ARTIST, ARTIST_TRACKS, ARTIST_PLAYLISTS,
        PLAYLIST, PLAYLIST_TRACKS, RADIO, LIKE_CHECK, LIKE_WRITE,
        FOLLOW_CHECK, FOLLOW_WRITE, FOLLOWERS, STREAM, OTHER_HTTP,
        CLIENT_REFRESH, LOGIN_PARSE, JSON_DECODE, TRACK_PARSE, PLAYLIST_PARSE, ARTIST_PARSE,
        HOME_SECTION, LIBRARY_SECTION, SEARCH_SECTION, ARTIST_SECTION, STREAM_RESOLVE
    }
    enum class Outcome { OK, EMPTY, HTTP_ERROR, IO, TIMEOUT, DNS, TLS, CANCELLED, ERROR }
    data class Ticket(val generation: Long, val stage: Stage, val start: Long, val http: Boolean)
    private var enabled = false
    private var generation = 0L
    private var start = clock()
    private var active = 0
    private var peak = 0
    private var requests = 0L
    private var success = 0L
    private var errors = 0L
    private var empty = 0L
    private var cancellations = 0L
    private var exchanges = 0L
    private var additionalExchanges = 0L
    private val counters = linkedMapOf<Pair<Stage, Outcome>, Long>()
    private val statuses = sortedMapOf<Int, Long>()
    private val events = ArrayDeque<String>()

    @Synchronized fun configure(value: Boolean) {
        if (enabled == value) return
        enabled = value
        reset()
    }

    @Synchronized fun reset() {
        generation++
        start = clock()
        active = 0; peak = 0
        requests = 0; success = 0; errors = 0; empty = 0; cancellations = 0
        exchanges = 0; additionalExchanges = 0
        counters.clear(); statuses.clear(); events.clear()
    }

    @Synchronized fun begin(stage: Stage, http: Boolean = false): Ticket? {
        if (!enabled) return null
        active++
        peak = maxOf(peak, active)
        if (http) requests++
        return Ticket(generation, stage, clock(), http)
    }

    @Synchronized fun exchange(ticket: Ticket, number: Int) {
        if (!enabled || ticket.generation != generation) return
        exchanges++
        if (number > 1) additionalExchanges++
    }

    @Synchronized fun status(ticket: Ticket, code: Int) {
        if (!enabled || ticket.generation != generation || code !in 100..599) return
        statuses[code] = (statuses[code] ?: 0L) + 1L
    }

    @Synchronized fun finish(ticket: Ticket, outcome: Outcome, status: Int? = null, attempts: Int = 0) {
        if (!enabled || ticket.generation != generation) return
        active = (active - 1).coerceAtLeast(0)
        if (ticket.http) when (outcome) {
            Outcome.OK -> success++
            Outcome.CANCELLED -> cancellations++
            else -> errors++
        } else if (outcome == Outcome.EMPTY) empty++
        val key = ticket.stage to outcome
        counters[key] = (counters[key] ?: 0L) + 1L
        val ms = ((clock() - ticket.start) / 1_000_000L).coerceAtLeast(0)
        val seconds = ((clock() - start) / 1_000_000_000L).coerceAtLeast(0)
        val httpDetail = if (ticket.http) " | exchanges=$attempts" +
            (status?.takeIf { it in 100..599 }?.let { " | HTTP $it" } ?: "") else ""
        // Successful per-item decodes are counted but do not flood the event history.
        if (outcome == Outcome.OK && ticket.stage in setOf(Stage.TRACK_PARSE, Stage.PLAYLIST_PARSE, Stage.ARTIST_PARSE)) return
        if (events.size == LIMIT) events.removeFirst()
        events.addLast("+${seconds}s [${outcome.name}] ${ticket.stage.name} | ${ms}ms$httpDetail")
    }

    /** Do not inspect exception messages, stack traces, URL paths, IDs or payloads. */
    fun errorType(error: Throwable): Outcome {
        var current: Throwable? = error
        var fallback = Outcome.ERROR
        repeat(8) {
            when (current ?: return fallback) {
                is CancellationException -> return Outcome.CANCELLED
                is SocketTimeoutException -> return Outcome.TIMEOUT
                is UnknownHostException -> return Outcome.DNS
                is SSLException -> return Outcome.TLS
                is IOException -> fallback = Outcome.IO
                else -> Unit
            }
            current = current?.cause
        }
        return fallback
    }

    /** For non-HTTP work such as decoding and stream resolution; never changes the result. */
    inline fun <T> observe(stage: Stage, block: () -> T): T {
        val ticket = begin(stage) ?: return block()
        var outcome = Outcome.OK
        try {
            val value = block()
            if (value == null || (value is Collection<*> && value.isEmpty())) outcome = Outcome.EMPTY
            return value
        } catch (e: Throwable) {
            outcome = errorType(e)
            throw e
        } finally {
            finish(ticket, outcome)
        }
    }

    @Synchronized fun report(signedIn: Boolean, locale: Locale): String {
        if (!enabled) return ""
        return buildString {
            appendLine("SoundCloud Diagnostic Report")
            appendLine("Version: $VERSION")
            appendLine("Diagnostics schema: 1")
            appendLine("Session seconds: ${((clock() - start) / 1_000_000_000L).coerceAtLeast(0)}")
            appendLine("Locale: ${locale.toLanguageTag()}")
            appendLine("Session: ${if (signedIn) "signed in" else "guest"}")
            appendLine("HTTP calls: $requests")
            appendLine("Successful requests: $success")
            appendLine("HTTP / network errors: $errors")
            appendLine("Cancelled requests: $cancellations")
            appendLine("HTTP exchanges: $exchanges")
            appendLine("Additional exchanges (retry/redirect): $additionalExchanges")
            appendLine("Empty operation results: $empty")
            appendLine("Active observations: $active")
            appendLine("Peak concurrent observations: $peak")
            appendLine("HTTP statuses:")
            statuses.forEach { (code, count) -> appendLine("  $code: $count") }
            appendLine("Operation counters:")
            counters.forEach { (key, count) -> appendLine("  ${key.first.name}.${key.second.name}: $count") }
            appendLine("Recent events (${events.size}/$LIMIT):")
            events.forEach { appendLine(it) }
        }
    }
}
