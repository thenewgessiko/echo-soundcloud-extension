package dev.brahmkshatriya.echo.extension

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Response
import java.io.IOException
import dev.brahmkshatriya.echo.extension.SoundCloudDiagnostics.Outcome

/** Per-call listener, no extra requests and no changes to OkHttp's retry policy. */
internal class SoundCloudHttpDiagnostics(
    private val diagnostics: SoundCloudDiagnostics,
    private val ticket: SoundCloudDiagnostics.Ticket
) : EventListener() {
    private var attempts = 0
    private var lastStatus: Int? = null
    private var finished = false

    @Synchronized override fun requestHeadersStart(call: Call) {
        attempts++
        diagnostics.exchange(ticket, attempts)
    }

    @Synchronized override fun responseHeadersEnd(call: Call, response: Response) {
        lastStatus = response.code
        diagnostics.status(ticket, response.code)
    }

    @Synchronized override fun callEnd(call: Call) {
        val outcome = when {
            call.isCanceled() -> Outcome.CANCELLED
            (lastStatus ?: 0) >= 400 -> Outcome.HTTP_ERROR
            else -> Outcome.OK
        }
        complete(outcome)
    }

    @Synchronized override fun callFailed(call: Call, ioe: IOException) {
        complete(if (call.isCanceled()) Outcome.CANCELLED else diagnostics.errorType(ioe))
    }

    private fun complete(outcome: Outcome) {
        if (finished) return
        finished = true
        diagnostics.finish(ticket, outcome, lastStatus, attempts)
    }
}
