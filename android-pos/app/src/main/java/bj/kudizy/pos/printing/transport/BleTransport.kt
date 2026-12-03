package bj.kudizy.pos.printing.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.util.Log
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import java.io.IOException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Bluetooth Low Energy link (GATT) to a printer that only speaks BLE. No pairing needed.
 *
 * GATT is callback-based; this class turns it into the blocking [PrinterTransport]
 * contract: every operation waits for its callback through [events]. The print queue
 * calls it from a single background thread, so only one GATT operation runs at a time.
 *
 * Missing permissions surface as [SecurityException], mapped to
 * [StatusCode.PERMISSION_DENIED]; hence the lint suppression.
 */
@SuppressLint("MissingPermission")
class BleTransport(
    private val context: Context,
    private val adapter: BluetoothAdapter?,
    private val address: String,
) : PrinterTransport {

    private sealed interface Event {
        data object Connected : Event
        data object Disconnected : Event
        data class ServicesDiscovered(val ok: Boolean) : Event
        data class MtuChanged(val mtu: Int) : Event
        data class Written(val ok: Boolean) : Event
        data object DescriptorWritten : Event
    }

    private val events = LinkedBlockingQueue<Event>()
    /** Bytes the printer sent back (status answers), filled from notifications. */
    private val received = LinkedBlockingQueue<Byte>()

    private var gatt: BluetoothGatt? = null
    private var profile: GattPrinterProfile? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var packetSize = MIN_PACKET_SIZE
    @Volatile private var connected = false

    override val isConnected: Boolean get() = connected

    override fun open() {
        if (adapter == null || !adapter.isEnabled) throw PrinterException(StatusCode.BT_OFF)
        try {
            val device = try {
                adapter.getRemoteDevice(address)
            } catch (e: IllegalArgumentException) {
                throw PrinterException(StatusCode.NOT_FOUND, e)
            }
            // A running discovery slows down or breaks new connections.
            adapter.cancelDiscovery()
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            await<Event.Connected>(CONNECT_TIMEOUT_MS) ?: throw IOException("BLE connection timed out")

            // A bigger MTU means fewer packets per ticket; the printer may refuse it.
            val g = gatt ?: throw IOException("BLE link closed")
            if (g.requestMtu(REQUESTED_MTU)) {
                await<Event.MtuChanged>(SHORT_TIMEOUT_MS)?.let { packetSize = maxOf(MIN_PACKET_SIZE, it.mtu - ATT_HEADER) }
            }

            if (!g.discoverServices()) throw IOException("Service discovery refused")
            val discovered = await<Event.ServicesDiscovered>(CONNECT_TIMEOUT_MS)
            if (discovered?.ok != true) throw IOException("Service discovery failed")

            val p = GattPrinterProfile.pick(g.services.flatMap { s ->
                s.characteristics.map { GattCharacteristicInfo(s.uuid, it.uuid, it.properties) }
            }) ?: run {
                // Lets us add an unknown vendor service: logcat tag "BleTransport".
                Log.w(TAG, "No writable characteristic on $address. Services: ${g.services.map { it.uuid }}")
                throw PrinterException(StatusCode.NOT_FOUND)
            }
            profile = p
            writeCharacteristic = g.characteristic(p.write)
            p.notify?.let { enableNotifications(g, it) }
            Log.i(TAG, "Connected to $address: write=${p.write.uuid} notify=${p.notify?.uuid} packet=$packetSize")
        } catch (e: PrinterException) {
            close()
            throw e
        } catch (e: SecurityException) {
            close()
            throw PrinterException(StatusCode.PERMISSION_DENIED, e)
        } catch (e: IOException) {
            close()
            throw PrinterException(StatusCode.OFFLINE, e)
        }
    }

    override fun write(bytes: ByteArray) {
        val g = gatt ?: throw IOException("Transport not open")
        val characteristic = writeCharacteristic ?: throw IOException("Transport not open")
        val withResponse = profile?.withResponse ?: true
        val type = if (withResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        for (packet in GattPrinterProfile.packets(bytes, packetSize)) {
            if (!connected) throw IOException("BLE link lost")
            startWrite(g, characteristic, packet, type)
            // Android reports every write, with or without response, once it has left the phone.
            val written = await<Event.Written>(WRITE_TIMEOUT_MS) ?: throw IOException("BLE write timed out")
            if (!written.ok) throw IOException("BLE write rejected")
            // Without acknowledgements nothing slows us down: give the printer buffer time to drain.
            if (!withResponse) Thread.sleep(NO_RESPONSE_PAUSE_MS)
        }
    }

    override fun readByte(timeoutMs: Long): Int? {
        val b = received.poll(timeoutMs, TimeUnit.MILLISECONDS)
        if (b == null && !connected) throw IOException("BLE link lost")
        return b?.toInt()?.and(0xFF)
    }

    override fun drain() = received.clear()

    override fun close() {
        connected = false
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        writeCharacteristic = null
        profile = null
        events.clear()
        received.clear()
    }

    // ---- GATT helpers --------------------------------------------------------------------

    /** Retries while Android's GATT queue is busy with the previous packet. */
    @Suppress("DEPRECATION") // pre-Android 13 write API
    private fun startWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, packet: ByteArray, type: Int) {
        repeat(BUSY_RETRIES) {
            val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, packet, type) == BluetoothGatt.GATT_SUCCESS
            } else {
                c.writeType = type
                c.value = packet
                g.writeCharacteristic(c)
            }
            if (started) return
            if (!connected) throw IOException("BLE link lost")
            Thread.sleep(BUSY_PAUSE_MS)
        }
        throw IOException("BLE write could not start")
    }

    /** Subscribes to the printer's answers; status detection simply stays off if it fails. */
    @Suppress("DEPRECATION") // pre-Android 13 descriptor API
    private fun enableNotifications(g: BluetoothGatt, info: GattCharacteristicInfo) {
        val c = g.characteristic(info) ?: return
        if (!g.setCharacteristicNotification(c, true)) return
        val descriptor = c.getDescriptor(CCCD_UUID) ?: return
        val value = if (info.properties and GattPrinterProfile.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(descriptor, value) == BluetoothGatt.GATT_SUCCESS
        } else {
            descriptor.value = value
            g.writeDescriptor(descriptor)
        }
        if (started) await<Event.DescriptorWritten>(SHORT_TIMEOUT_MS)
    }

    private fun BluetoothGatt.characteristic(info: GattCharacteristicInfo): BluetoothGattCharacteristic? =
        getService(info.service)?.getCharacteristic(info.uuid)

    /**
     * Waits for the next event of type [T], skipping unrelated ones.
     * @return null on timeout. @throws IOException if the link drops meanwhile.
     */
    private inline fun <reified T : Event> await(timeoutMs: Long): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return null
            when (val event = events.poll(left, TimeUnit.MILLISECONDS)) {
                null -> return null
                is T -> return event
                Event.Disconnected -> throw IOException("BLE link lost")
                else -> Unit
            }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            connected = status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED
            events.offer(if (connected) Event.Connected else Event.Disconnected)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            events.offer(Event.ServicesDiscovered(status == BluetoothGatt.GATT_SUCCESS))
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            events.offer(Event.MtuChanged(if (status == BluetoothGatt.GATT_SUCCESS) mtu else DEFAULT_MTU))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            events.offer(Event.Written(status == BluetoothGatt.GATT_SUCCESS))
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            events.offer(Event.DescriptorWritten)
        }

        // Android 13+ calls this one…
        override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            value.forEach(received::offer)
        }

        // …and older versions this one.
        @Deprecated("Replaced on Android 13 by the overload with a value")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                c.value?.forEach(received::offer)
            }
        }
    }

    private companion object {
        const val TAG = "BleTransport"
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val SHORT_TIMEOUT_MS = 3_000L
        const val WRITE_TIMEOUT_MS = 5_000L
        const val REQUESTED_MTU = 247
        const val DEFAULT_MTU = 23
        const val ATT_HEADER = 3
        const val MIN_PACKET_SIZE = DEFAULT_MTU - ATT_HEADER
        const val NO_RESPONSE_PAUSE_MS = 10L
        const val BUSY_RETRIES = 50
        const val BUSY_PAUSE_MS = 10L

        /** Client Characteristic Configuration descriptor: turns notifications on. */
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
