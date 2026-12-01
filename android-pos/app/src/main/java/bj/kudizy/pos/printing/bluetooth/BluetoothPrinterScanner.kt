package bj.kudizy.pos.printing.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import bj.kudizy.pos.printing.model.BluetoothPrinter
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import bj.kudizy.pos.printing.model.TransportType
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bluetooth side of printer management: adapter state, permissions, paired devices,
 * nearby discovery and pairing. Does not talk to printers (see the transports).
 *
 * Every method checks permissions first and reports [StatusCode.PERMISSION_DENIED];
 * hence the lint suppression.
 */
@SuppressLint("MissingPermission")
class BluetoothPrinterScanner(private val context: Context) {

    val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    val isAvailable: Boolean get() = adapter != null

    val isEnabled: Boolean get() = adapter?.isEnabled == true

    /**
     * Runtime permissions to request. Android 12+ has dedicated Bluetooth permissions;
     * before that, discovering nearby devices requires the location permission.
     */
    val requiredPermissions: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasPermissions(): Boolean = requiredPermissions.all(::isGranted)

    /** Connecting and listing paired devices only needs this one (none before Android 12). */
    fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || isGranted(Manifest.permission.BLUETOOTH_CONNECT)

    /** Devices already paired in Android settings. */
    fun pairedPrinters(): List<BluetoothPrinter> {
        val adapter = readyAdapter(needsScan = false)
        return guarded { adapter.bondedDevices.map { it.toPrinter() }.sortedBy { it.name.lowercase() } }
    }

    /**
     * Scans for nearby devices for up to [durationMs] (a classic discovery lasts ~12 s).
     * On Android 10-11 the location service must also be on, or nothing is found.
     */
    suspend fun discover(durationMs: Long = 12_000): List<BluetoothPrinter> {
        val adapter = readyAdapter(needsScan = true)
        val found = LinkedHashMap<String, BluetoothPrinter>()
        guarded {
            withTimeoutOrNull(durationMs) {
                broadcasts(
                    BluetoothAdapter.ACTION_DISCOVERY_STARTED,
                    BluetoothDevice.ACTION_FOUND,
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED,
                ) {
                    adapter.cancelDiscovery()
                    adapter.startDiscovery()
                }
                    // cancelDiscovery() of an earlier scan sends its own FINISHED: ignore
                    // everything until our scan has actually started.
                    .dropWhile { it.action != BluetoothAdapter.ACTION_DISCOVERY_STARTED }
                    .takeWhile { it.action != BluetoothAdapter.ACTION_DISCOVERY_FINISHED }
                    .filter { it.action == BluetoothDevice.ACTION_FOUND }
                    .collect { intent ->
                        val device = intent.device() ?: return@collect
                        // device.name is often still null during a scan; the intent carries it.
                        val name = intent.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: device.name
                        // A device can be reported several times: keep the first known name.
                        if (name != null || device.address !in found) {
                            found[device.address] = device.toPrinter().copy(name = name ?: device.address)
                        }
                    }
            }
            adapter.cancelDiscovery()
        }
        return found.values.toList()
    }

    /**
     * Pairs with [address] if needed. Android shows its own pairing dialog (PIN), so this
     * may wait for the user.
     *
     * @return the paired device, or throws [PrinterException] ([StatusCode.NOT_FOUND] if
     *   pairing was refused or timed out).
     */
    suspend fun ensureBonded(address: String, timeoutMs: Long = 60_000): BluetoothPrinter {
        val adapter = readyAdapter(needsScan = false)
        return guarded {
            val device = adapter.getRemoteDevice(address)
            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                val bonded = withTimeoutOrNull(timeoutMs) {
                    broadcasts(BluetoothDevice.ACTION_BOND_STATE_CHANGED) { device.createBond() }
                        .map { it.device()?.takeIf { d -> d.address == address }?.bondState }
                        .first { it == BluetoothDevice.BOND_BONDED || it == BluetoothDevice.BOND_NONE }
                } == BluetoothDevice.BOND_BONDED
                if (!bonded) throw PrinterException(StatusCode.NOT_FOUND)
            }
            device.toPrinter()
        }
    }

    /** Whether Android knows [address] as a dual-mode device (classic + BLE). */
    fun isDualMode(address: String): Boolean = guarded {
        adapter?.getRemoteDevice(address)?.type == BluetoothDevice.DEVICE_TYPE_DUAL
    }

    /** Emits `true` / `false` each time Bluetooth is switched on / off. */
    fun enabledChanges(): Flow<Boolean> =
        broadcasts(BluetoothAdapter.ACTION_STATE_CHANGED)
            .map { it.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) }
            // Ignore the transitional TURNING_ON / TURNING_OFF states.
            .filter { it == BluetoothAdapter.STATE_ON || it == BluetoothAdapter.STATE_OFF }
            .map { it == BluetoothAdapter.STATE_ON }

    // ---- Helpers ------------------------------------------------------------------------

    private fun readyAdapter(needsScan: Boolean): BluetoothAdapter {
        val adapter = adapter
        if (adapter == null || !adapter.isEnabled) throw PrinterException(StatusCode.BT_OFF)
        val allowed = if (needsScan) hasPermissions() else hasConnectPermission()
        if (!allowed) throw PrinterException(StatusCode.PERMISSION_DENIED)
        return adapter
    }

    /** Permissions can be revoked at any time from settings: map that to a clear state. */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw PrinterException(StatusCode.PERMISSION_DENIED, e)
    }

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** System broadcasts for [actions] as a Flow; [onRegistered] runs once listening. */
    private fun broadcasts(vararg actions: String, onRegistered: () -> Unit = {}): Flow<Intent> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent)
            }
        }
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        // Bluetooth broadcasts come from the Bluetooth system app, hence EXPORTED.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onRegistered()
        awaitClose { context.unregisterReceiver(receiver) }
    }

    private fun Intent.device(): BluetoothDevice? =
        IntentCompat.getParcelableExtra(this, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    // BLE-only devices need the GATT transport; classic and dual-mode ones use SPP.
    private fun BluetoothDevice.toPrinter() = BluetoothPrinter(
        name = name ?: address,
        address = address,
        transport = if (type == BluetoothDevice.DEVICE_TYPE_LE) TransportType.BLE else TransportType.BLUETOOTH,
    )
}
