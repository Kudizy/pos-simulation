package bj.kudizy.pos.printing.transport

import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Raw TCP link (port 9100). Used for network printers and, during development, for the
 * Docker ESC/POS simulator reached from the emulator at `10.0.2.2:9100`.
 *
 * @param address `host` or `host:port`.
 */
class TcpTransport(private val address: String) : StreamPrinterTransport() {

    private var socket: Socket? = null

    // Network printers (and the simulator) end a job when the connection closes:
    // keeping it open would leave the ticket unprinted.
    override val keepsConnectionOpen: Boolean = false

    override fun connect(): Pair<InputStream, OutputStream> {
        val host = address.substringBefore(':')
        val port = address.substringAfter(':', "").toIntOrNull() ?: DEFAULT_PORT
        try {
            val s = Socket().apply { connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS) }
            socket = s
            return s.getInputStream() to s.getOutputStream()
        } catch (e: IOException) {
            throw PrinterException(StatusCode.OFFLINE, e)
        } catch (e: IllegalArgumentException) {
            throw PrinterException(StatusCode.NOT_FOUND, e) // malformed host or port
        }
    }

    override fun disconnect() {
        socket?.close()
        socket = null
    }

    private companion object {
        const val DEFAULT_PORT = 9100
        const val CONNECT_TIMEOUT_MS = 3_000
    }
}
