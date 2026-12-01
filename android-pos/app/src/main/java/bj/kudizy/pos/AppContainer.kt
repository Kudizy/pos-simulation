package bj.kudizy.pos

import android.content.Context
import bj.kudizy.pos.printing.PrintQueue
import bj.kudizy.pos.printing.PrinterRepository
import bj.kudizy.pos.printing.PrinterService
import bj.kudizy.pos.printing.bluetooth.BluetoothPrinterScanner
import bj.kudizy.pos.printing.model.TransportType
import bj.kudizy.pos.printing.transport.BleTransport
import bj.kudizy.pos.printing.transport.BluetoothTransport
import bj.kudizy.pos.printing.transport.TcpTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Composition root: creates the app-wide services once and wires them together.
 * Manual injection is enough at this size; swap for Hilt if the graph grows.
 */
class AppContainer(context: Context) {

    /** Lives as long as the process, so a ticket keeps printing if the screen is recreated. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val repository = PrinterRepository(context)

    val scanner = BluetoothPrinterScanner(context)

    val printQueue = PrintQueue(
        scope = appScope,
        currentPrinter = repository::get,
        transportFactory = { config ->
            when (config.transport) {
                TransportType.BLUETOOTH -> BluetoothTransport(scanner.adapter, config.address)
                TransportType.BLE -> BleTransport(context, scanner.adapter, config.address)
                TransportType.TCP -> TcpTransport(config.address)
            }
        },
    )

    val printerService = PrinterService(scanner, repository, printQueue)
}
