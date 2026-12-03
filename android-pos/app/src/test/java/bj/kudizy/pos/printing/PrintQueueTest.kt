package bj.kudizy.pos.printing

import bj.kudizy.pos.printing.model.Block
import bj.kudizy.pos.printing.model.PrintOutcome
import bj.kudizy.pos.printing.model.PrinterConfig
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import bj.kudizy.pos.printing.model.Ticket
import bj.kudizy.pos.printing.model.TransportType
import bj.kudizy.pos.printing.transport.PrinterTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

class PrintQueueTest {

    /** In-memory printer: records every ticket, can be made unreachable or to fail. */
    private class FakePrinter {
        val printedJobs: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var reachable = true
        @Volatile var failNextWrite = false
        /** Answer to DLE EOT, or null for a model that ignores it. */
        @Volatile var statusByte: Int? = 0x12
        var opens = 0
        var closes = 0
        @Volatile var perJobConnection = false

        fun transport() = object : PrinterTransport {
            private var open = false
            override val keepsConnectionOpen get() = !perJobConnection
            override fun open() {
                if (!reachable) throw PrinterException(StatusCode.OFFLINE)
                opens++
                open = true
            }
            override fun write(bytes: ByteArray) {
                if (!open || !reachable) throw IOException("link down")
                if (bytes.size <= 3) return // DLE EOT status request
                if (failNextWrite) { failNextWrite = false; throw IOException("broken pipe") }
                // The job id is printed in the ticket text: recover it to check the order.
                printedJobs += String(bytes, Charsets.ISO_8859_1).substringAfter("JOB=").substringBefore('\n')
            }
            override fun readByte(timeoutMs: Long): Int? = if (!reachable) throw IOException("link down") else statusByte
            override fun drain() = Unit
            override fun close() { if (open) closes++; open = false }
        }
    }

    private val printer = FakePrinter()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var config: PrinterConfig? = PrinterConfig("AA:BB", "Fake", TransportType.BLUETOOTH)
    private val queue = PrintQueue(scope, { config }, { printer.transport() }, statusTimeoutMs = 10)

    @After
    fun tearDown() = scope.cancel()

    private fun ticket(jobId: String) = Ticket(jobId, 80, listOf(Block.Text("JOB=$jobId")))

    @Test
    fun `50 tickets sent at once are all printed in order`() = runBlocking {
        val ids = (1..50).map { "job-$it" }
        // Calls start sequentially, so they enter the queue in this order.
        val results = ids.map { id -> async { queue.print(ticket(id)) }.also { yieldUntilQueued() } }.awaitAll()
        assertTrue(results.all { it is PrintOutcome.Printed && !it.duplicate })
        assertEquals(ids, printer.printedJobs)
    }

    @Test
    fun `same job id twice at once prints once`() = runBlocking {
        val results = listOf(async { queue.print(ticket("A")) }, async { queue.print(ticket("A")) }).awaitAll()
        assertEquals(listOf("A"), printer.printedJobs)
        assertEquals(1, results.count { (it as PrintOutcome.Printed).duplicate })
    }

    @Test
    fun `same job id after success is not printed again`() = runBlocking {
        queue.print(ticket("A"))
        val again = queue.print(ticket("A"))
        assertEquals(PrintOutcome.Printed("A", duplicate = true), again)
        assertEquals(listOf("A"), printer.printedJobs)
    }

    @Test
    fun `same job id after a failure is printed on retry`() = runBlocking {
        printer.failNextWrite = true
        assertEquals(PrintOutcome.Failed("A", StatusCode.PRINT_FAILED), queue.print(ticket("A")))
        assertEquals(PrintOutcome.Printed("A", duplicate = false), queue.print(ticket("A")))
        assertEquals(listOf("A"), printer.printedJobs)
    }

    @Test
    fun `printer switched off then on works for the next ticket`() = runBlocking {
        queue.print(ticket("A"))
        printer.reachable = false
        assertEquals(PrintOutcome.Failed("B", StatusCode.OFFLINE), queue.print(ticket("B")))
        printer.reachable = true
        assertEquals(PrintOutcome.Printed("C", duplicate = false), queue.print(ticket("C")))
        assertEquals(listOf("A", "C"), printer.printedJobs)
    }

    @Test
    fun `paper out is reported before printing`() = runBlocking {
        printer.statusByte = 0x72 // valid status byte with paper-end bits
        assertEquals(PrintOutcome.Failed("A", StatusCode.PAPER_OUT), queue.print(ticket("A")))
        assertTrue(printer.printedJobs.isEmpty())
        assertEquals(StatusCode.PAPER_OUT, queue.printerStatus.value)
    }

    @Test
    fun `printer ignoring status requests still prints`() = runBlocking {
        printer.statusByte = null
        assertEquals(PrintOutcome.Printed("A", duplicate = false), queue.print(ticket("A")))
        assertEquals(PrintOutcome.Printed("B", duplicate = false), queue.print(ticket("B")))
        assertEquals(1, printer.opens) // silence on a fresh link is not treated as a dead link
    }

    @Test
    fun `network printers get one connection per ticket`() = runBlocking {
        printer.perJobConnection = true
        queue.print(ticket("A"))
        queue.print(ticket("B"))
        assertEquals(listOf("A", "B"), printer.printedJobs)
        assertEquals(2, printer.opens)
        assertEquals(2, printer.closes) // closed before the result is returned
    }

    @Test
    fun `no printer chosen`() = runBlocking {
        config = null
        assertEquals(PrintOutcome.Failed("A", StatusCode.NO_PRINTER), queue.print(ticket("A")))
        assertEquals(StatusCode.NO_PRINTER, queue.probe())
    }

    // ---- Live state while idle ----------------------------------------------------------

    // Lazy: only the tests below start a watching queue, so it never touches the others.
    private val watched by lazy {
        PrintQueue(scope, { config }, { printer.transport() }, statusTimeoutMs = 10, idleCheckMs = 20, reconnectMs = 20)
    }

    private suspend fun awaitStatus(expected: StatusCode) {
        withTimeoutOrNull(2_000) { watched.printerStatus.first { it == expected } }
        assertEquals(expected, watched.printerStatus.value)
    }

    @Test
    fun `cover opened then closed while idle is reported without printing`() = runBlocking {
        awaitStatus(StatusCode.READY) // connects by itself, no ticket needed
        printer.statusByte = 0x16 // cover-open bit
        awaitStatus(StatusCode.COVER_OPEN)
        printer.statusByte = 0x12
        awaitStatus(StatusCode.READY)
        assertTrue(printer.printedJobs.isEmpty())
    }

    @Test
    fun `printer switched off then on while idle is reported both ways`() = runBlocking {
        awaitStatus(StatusCode.READY)
        printer.reachable = false
        awaitStatus(StatusCode.OFFLINE)
        printer.reachable = true
        awaitStatus(StatusCode.READY)
    }

    @Test
    fun `network printers are never watched`() = runBlocking {
        config = PrinterConfig("10.0.0.5:9100", "Net", TransportType.TCP)
        watched // start it
        kotlinx.coroutines.delay(200)
        assertEquals(0, printer.opens) // an idle connection would print an empty job
    }

    /** Lets the just-started coroutine reach the queue before starting the next one. */
    private suspend fun yieldUntilQueued() = kotlinx.coroutines.delay(1)
}
