package bj.kudizy.pos.printing

import bj.kudizy.pos.printing.bluetooth.BluetoothPrinterScanner
import bj.kudizy.pos.printing.model.PrintOutcome
import bj.kudizy.pos.printing.model.PrinterConfig
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.PrinterList
import bj.kudizy.pos.printing.model.PrinterStatus
import bj.kudizy.pos.printing.model.StatusCode
import bj.kudizy.pos.printing.model.Ticket
import bj.kudizy.pos.printing.model.TransportType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Entry point of the printing layer: the printer use cases the till can trigger.
 * Independent of the WebView and of the bridge message format.
 *
 * Every function is main-safe (blocking work is moved to [Dispatchers.IO]) and reports
 * failures as [bj.kudizy.pos.printing.model.PrinterException].
 */
class PrinterService(
    private val scanner: BluetoothPrinterScanner,
    private val repository: PrinterRepository,
    private val queue: PrintQueue,
) {

    /** Current Bluetooth, permission and printer state; connects to the printer to check it. */
    suspend fun status(): PrinterStatus {
        val printer = withContext(Dispatchers.IO) { repository.get() }
        val code = when {
            printer == null -> StatusCode.NO_PRINTER
            printer.usesBluetooth && !scanner.isEnabled -> StatusCode.BT_OFF
            printer.usesBluetooth && !scanner.hasConnectPermission() -> StatusCode.PERMISSION_DENIED
            else -> queue.probe()
        }
        return PrinterStatus(
            code = code,
            bluetoothAvailable = scanner.isAvailable,
            bluetoothEnabled = scanner.isEnabled,
            permissionGranted = scanner.hasPermissions(),
            printer = printer,
        )
    }

    /** Paired devices, plus nearby unpaired ones when [discover] is true (takes ~12 s). */
    suspend fun listPrinters(discover: Boolean): PrinterList =
        withContext(Dispatchers.IO) {
            val paired = scanner.pairedPrinters()
            val found = if (discover) {
                val pairedAddresses = paired.map { it.address }.toSet()
                scanner.discover().filterNot { it.address in pairedAddresses }
            } else {
                emptyList()
            }
            PrinterList(paired, found)
        }

    /**
     * Saves [config] as the printer to use, pairing it first if it is a Bluetooth classic
     * device that is not paired yet (BLE printers need no pairing). The returned status
     * tells whether it is ready.
     */
    suspend fun selectPrinter(config: PrinterConfig): PrinterStatus {
        val saved = if (config.transport == TransportType.BLUETOOTH) {
            try {
                config.copy(name = scanner.ensureBonded(config.address).name)
            } catch (e: PrinterException) {
                // Some dual-mode printers refuse classic pairing but print over BLE without it.
                if (e.code != StatusCode.NOT_FOUND || !scanner.isDualMode(config.address)) throw e
                config.copy(transport = TransportType.BLE)
            }
        } else {
            config
        }
        withContext(Dispatchers.IO) { repository.save(saved) }
        return status()
    }

    /** Prints [ticket] through the queue (ordered, de-duplicated by job id). */
    suspend fun print(ticket: Ticket): PrintOutcome = queue.print(ticket)

    private val PrinterConfig.usesBluetooth: Boolean
        get() = transport == TransportType.BLUETOOTH || transport == TransportType.BLE
}
