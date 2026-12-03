package bj.kudizy.pos.printing.transport

import bj.kudizy.pos.printing.model.PrinterException
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A byte link to one printer. Implementations block: always call them from a
 * background thread (the print queue does).
 */
interface PrinterTransport : Closeable {

    /**
     * Whether the link may stay open between tickets. False when the printer only
     * prints once the connection is closed (raw TCP / port 9100 "one job per connection").
     */
    val keepsConnectionOpen: Boolean get() = true

    /**
     * False once the link is known to be down without having to send anything (BLE
     * reports disconnections). Stream links cannot tell and always answer true.
     */
    val isConnected: Boolean get() = true

    /** Connects to the printer. @throws PrinterException with the reason when it cannot. */
    fun open()

    /** Sends raw bytes. @throws IOException when the link is broken. */
    fun write(bytes: ByteArray)

    /**
     * Reads one byte, or returns `null` if nothing arrives within [timeoutMs].
     * @throws IOException when the link is broken.
     */
    fun readByte(timeoutMs: Long): Int?

    /** Discards bytes left from an earlier exchange so the next answer is not misread. */
    fun drain()
}

/** Shared stream logic for transports that expose an input and an output stream. */
abstract class StreamPrinterTransport : PrinterTransport {

    private var input: InputStream? = null
    private var output: OutputStream? = null

    /** Opens the underlying connection and returns its streams. */
    protected abstract fun connect(): Pair<InputStream, OutputStream>

    /** Closes the underlying connection. */
    protected abstract fun disconnect()

    override fun open() {
        val (i, o) = connect()
        input = i
        output = o
    }

    override fun write(bytes: ByteArray) {
        val out = output ?: throw IOException("Transport not open")
        // Cheap Bluetooth printers have small buffers: send in chunks rather than one burst.
        var offset = 0
        while (offset < bytes.size) {
            val length = minOf(CHUNK_SIZE, bytes.size - offset)
            out.write(bytes, offset, length)
            out.flush()
            offset += length
        }
    }

    override fun readByte(timeoutMs: Long): Int? {
        val inp = input ?: throw IOException("Transport not open")
        // Bluetooth streams have no read timeout: poll available() instead of blocking forever.
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (inp.available() > 0) {
                val b = inp.read()
                if (b < 0) throw IOException("Connection closed by the printer")
                return b
            }
            Thread.sleep(POLL_INTERVAL_MS)
        }
        return null
    }

    override fun drain() {
        val inp = input ?: return
        while (inp.available() > 0) inp.read()
    }

    override fun close() {
        input = null
        output = null
        runCatching { disconnect() }
    }

    private companion object {
        const val CHUNK_SIZE = 512
        const val POLL_INTERVAL_MS = 20L
    }
}
