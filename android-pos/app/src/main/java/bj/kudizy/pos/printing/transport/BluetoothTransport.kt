package bj.kudizy.pos.printing.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Bluetooth classic link (SPP / RFCOMM) to a paired printer.
 *
 * Missing permissions surface as [SecurityException], mapped to
 * [StatusCode.PERMISSION_DENIED]; hence the lint suppression.
 */
@SuppressLint("MissingPermission")
class BluetoothTransport(
    private val adapter: BluetoothAdapter?,
    private val address: String,
) : StreamPrinterTransport() {

    private var socket: BluetoothSocket? = null

    override fun connect(): Pair<InputStream, OutputStream> {
        if (adapter == null || !adapter.isEnabled) throw PrinterException(StatusCode.BT_OFF)
        try {
            val device = adapter.bondedDevices.firstOrNull { it.address == address }
                ?: throw PrinterException(StatusCode.NOT_FOUND)
            // A running discovery makes RFCOMM connections very slow or fail.
            adapter.cancelDiscovery()
            val s = try {
                device.createRfcommSocketToServiceRecord(SPP_UUID).connectOrClose()
            } catch (e: IOException) {
                // Some printers only accept unauthenticated (insecure) RFCOMM sockets.
                device.createInsecureRfcommSocketToServiceRecord(SPP_UUID).connectOrClose()
            }
            socket = s
            return s.inputStream to s.outputStream
        } catch (e: SecurityException) {
            throw PrinterException(StatusCode.PERMISSION_DENIED, e)
        } catch (e: IOException) {
            throw PrinterException(StatusCode.OFFLINE, e)
        }
    }

    override fun disconnect() {
        socket?.close()
        socket = null
    }

    private fun BluetoothSocket.connectOrClose(): BluetoothSocket = try {
        connect()
        this
    } catch (e: IOException) {
        runCatching { close() }
        throw e
    }

    private companion object {
        /** Standard Serial Port Profile UUID, used by Bluetooth receipt printers. */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
