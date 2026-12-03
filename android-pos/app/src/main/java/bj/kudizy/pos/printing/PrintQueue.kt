package bj.kudizy.pos.printing

import bj.kudizy.pos.printing.escpos.EscPosEncoder
import bj.kudizy.pos.printing.escpos.PrinterStatusParser
import bj.kudizy.pos.printing.model.PrintOutcome
import bj.kudizy.pos.printing.model.PrinterConfig
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import bj.kudizy.pos.printing.model.Ticket
import bj.kudizy.pos.printing.model.TransportType
import bj.kudizy.pos.printing.transport.PrinterTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.io.IOException

/**
 * Serializes every printer access through a single worker, so tickets come out one by
 * one, in arrival order, and the socket is never used by two callers at once.
 *
 * Duplicate protection (double tap, retry after a network glitch):
 * - same job id while it is queued or printing: the caller waits for the first one and
 *   gets its result with `duplicate = true`;
 * - same job id already printed: answered `duplicate = true` without printing;
 * - same job id after a failure: printed again, since nothing came out.
 *
 * The connection is kept open between tickets and re-opened lazily, so a printer
 * switched off and on again works for the next ticket without any user action.
 *
 * Live state: when no request arrives for [idleCheckMs], the worker checks the printer
 * (cover, paper, link) and publishes any change on [printerStatus]; an unreachable
 * printer is retried every [reconnectMs]. Network printers are not watched: opening a
 * raw TCP connection would print an empty job.
 *
 * @param currentPrinter returns the printer chosen by the user, read on every request.
 * @param transportFactory creates an unopened link for a printer.
 */
class PrintQueue(
    scope: CoroutineScope,
    private val currentPrinter: () -> PrinterConfig?,
    private val transportFactory: (PrinterConfig) -> PrinterTransport,
    private val statusTimeoutMs: Long = 500,
    private val idleCheckMs: Long = 2_000,
    private val reconnectMs: Long = 5_000,
    workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private sealed interface Request
    private class PrintRequest(val ticket: Ticket, val result: CompletableDeferred<PrintOutcome>) : Request
    private class ProbeRequest(val result: CompletableDeferred<StatusCode>) : Request

    private val requests = Channel<Request>(Channel.UNLIMITED)

    // Shared with callers: guarded by [lock].
    private val lock = Any()
    private val inFlight = HashMap<String, CompletableDeferred<PrintOutcome>>()
    private val printedJobIds = LinkedHashSet<String>()

    // Confined to the worker coroutine: no locking needed.
    private var transport: PrinterTransport? = null
    private var transportConfig: PrinterConfig? = null
    /** Whether each printer (by address) answers DLE EOT; unknown until first tried. */
    private val statusSupport = HashMap<String, Boolean>()
    private var lastReconnectAt = 0L

    private val _printerStatus = MutableStateFlow<StatusCode?>(null)

    /** Last known printer state, updated after every print or probe. */
    val printerStatus: StateFlow<StatusCode?> = _printerStatus.asStateFlow()

    init {
        scope.launch(workerDispatcher) {
            while (true) {
                when (val request = nextRequest()) {
                    null -> watch()
                    is PrintRequest -> {
                        val outcome = runPrint(request.ticket)
                        releasePerJobLink()
                        finish(request, outcome)
                    }
                    is ProbeRequest -> {
                        val code = runProbe()
                        releasePerJobLink()
                        request.result.complete(code)
                    }
                }
            }
        }
    }

    /** Queues [ticket] and suspends until it is printed or has failed. */
    suspend fun print(ticket: Ticket): PrintOutcome {
        val (result, duplicate) = synchronized(lock) {
            if (ticket.jobId in printedJobIds) return PrintOutcome.Printed(ticket.jobId, duplicate = true)
            val pending = inFlight[ticket.jobId]
            if (pending != null) {
                pending to true
            } else {
                val created = CompletableDeferred<PrintOutcome>()
                inFlight[ticket.jobId] = created
                requests.trySend(PrintRequest(ticket, created))
                created to false
            }
        }
        val outcome = result.await()
        return if (duplicate && outcome is PrintOutcome.Printed) outcome.copy(duplicate = true) else outcome
    }

    /** Connects to the chosen printer if needed and returns its current state. */
    suspend fun probe(): StatusCode {
        val result = CompletableDeferred<StatusCode>()
        requests.trySend(ProbeRequest(result))
        return result.await()
    }

    // ---- Worker side -------------------------------------------------------------------

    /** The next request, or null after [idleCheckMs] without any (select never drops one). */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun nextRequest(): Request? = select {
        requests.onReceive { it }
        onTimeout(idleCheckMs) { null }
    }

    /** Idle check: publishes cover / paper / link changes without waiting for a ticket. */
    private fun watch() {
        val config = currentPrinter() ?: return
        if (config.transport == TransportType.TCP) return
        val link = transport
        if (link == null || transportConfig != config) {
            val now = System.currentTimeMillis()
            if (now - lastReconnectAt < reconnectMs) return
            lastReconnectAt = now
            runProbe() // reconnects, so a printer switched back on shows "ready" by itself
            return
        }
        val code = try {
            when {
                !link.isConnected -> null
                statusSupport[config.address] != true -> return // model cannot report: nothing to watch
                else -> queryStatus(link, config.address)
            }
        } catch (e: Exception) {
            null
        }
        if (code == null) {
            // Silent or dropped link: the printer was switched off or went out of range.
            closeTransport()
            lastReconnectAt = System.currentTimeMillis()
        }
        _printerStatus.value = code ?: StatusCode.OFFLINE
    }

    private fun finish(request: PrintRequest, outcome: PrintOutcome) {
        synchronized(lock) {
            inFlight.remove(outcome.jobId)
            if (outcome is PrintOutcome.Printed) {
                printedJobIds += outcome.jobId
                if (printedJobIds.size > MAX_REMEMBERED_JOBS) printedJobIds.remove(printedJobIds.first())
            }
        }
        request.result.complete(outcome)
    }

    private fun runPrint(ticket: Ticket): PrintOutcome {
        val code = try {
            val config = currentPrinter() ?: throw PrinterException(StatusCode.NO_PRINTER)
            val bytes = EscPosEncoder(config.codePage, config.codePageNumber).encode(ticket)
            val link = readyTransport(config)
            try {
                link.write(bytes)
            } catch (e: IOException) {
                // Not retried automatically: part of the ticket may already be printed,
                // and a blind retry could print it twice. The till offers "Réessayer".
                closeTransport()
                throw PrinterException(StatusCode.PRINT_FAILED, e)
            }
            StatusCode.READY
        } catch (e: PrinterException) {
            e.code
        } catch (e: Exception) {
            // Never let an unexpected error kill the worker: every later ticket would hang.
            closeTransport()
            StatusCode.PRINT_FAILED
        }
        // PRINT_FAILED describes the job, not the printer: a broken write means it is unreachable.
        _printerStatus.value = if (code == StatusCode.PRINT_FAILED) StatusCode.OFFLINE else code
        return if (code == StatusCode.READY) {
            PrintOutcome.Printed(ticket.jobId, duplicate = false)
        } else {
            PrintOutcome.Failed(ticket.jobId, code)
        }
    }

    private fun runProbe(): StatusCode {
        val code = try {
            val config = currentPrinter() ?: throw PrinterException(StatusCode.NO_PRINTER)
            readyTransport(config)
            StatusCode.READY
        } catch (e: PrinterException) {
            e.code
        } catch (e: Exception) {
            closeTransport()
            StatusCode.OFFLINE
        }
        _printerStatus.value = code
        return code
    }

    /**
     * Returns an open link to a printer that is ready (or whose state cannot be read).
     * A reused link that no longer answers is considered stale and re-opened once.
     *
     * @throws PrinterException when the printer is unreachable, out of paper, cover open…
     */
    private fun readyTransport(config: PrinterConfig): PrinterTransport {
        while (true) {
            val reused = transport != null && transportConfig == config
            val link = connect(config)
            val status = try {
                queryStatus(link, config.address)
            } catch (e: IOException) {
                closeTransport()
                if (reused) continue
                throw PrinterException(StatusCode.OFFLINE, e)
            }
            when {
                status != null -> {
                    statusSupport[config.address] = true
                    if (status != StatusCode.READY) throw PrinterException(status)
                    return link
                }
                // It answered before and is silent now: the link died (printer switched off).
                reused && statusSupport[config.address] == true -> closeTransport()
                else -> {
                    // No answer on a fresh link: this model ignores DLE EOT. Paper and cover
                    // states cannot be detected, and we stop asking to avoid a delay per ticket.
                    if (statusSupport[config.address] == null) statusSupport[config.address] = false
                    return link
                }
            }
        }
    }

    /** Asks the printer for its real-time state; `null` when it does not answer. */
    private fun queryStatus(link: PrinterTransport, address: String): StatusCode? {
        if (statusSupport[address] == false) return null
        link.drain()
        link.write(PrinterStatusParser.REQUEST_OFFLINE_CAUSE)
        val cause = link.readByte(statusTimeoutMs)
        link.write(PrinterStatusParser.REQUEST_PAPER_SENSOR)
        val paper = link.readByte(statusTimeoutMs)
        return PrinterStatusParser.parse(cause, paper)
    }

    private fun connect(config: PrinterConfig): PrinterTransport {
        transport?.let { if (transportConfig == config && it.isConnected) return it }
        closeTransport()
        val link = transportFactory(config)
        try {
            link.open()
        } catch (e: Exception) {
            link.close()
            throw e
        }
        transport = link
        transportConfig = config
        return link
    }

    /** Closes links that print on close (raw TCP), before the caller is told the result. */
    private fun releasePerJobLink() {
        if (transport?.keepsConnectionOpen == false) closeTransport()
    }

    private fun closeTransport() {
        transport?.close()
        transport = null
        transportConfig = null
    }

    private companion object {
        /** Enough to cover any realistic retry window of the till. */
        const val MAX_REMEMBERED_JOBS = 500
    }
}
