package bj.kudizy.pos.printing.model

import bj.kudizy.pos.printing.escpos.CodePage

/** How the app reaches the printer. [wireName] is the value used by the bridge. */
enum class TransportType(val wireName: String) {
    /** Bluetooth classic (SPP): phones and tablets at the counter. */
    BLUETOOTH("bt"),

    /** Bluetooth Low Energy (GATT): printers that only advertise over BLE. */
    BLE("ble"),

    /** Raw TCP on port 9100: network printers and the Docker simulator (emulator testing). */
    TCP("tcp");

    companion object {
        fun fromWire(value: String): TransportType? = entries.firstOrNull { it.wireName == value }
    }
}

/**
 * The printer chosen by the shopkeeper, persisted across restarts.
 *
 * @property address Bluetooth MAC address, or `host:port` for [TransportType.TCP].
 * @property codePageNumber value sent with `ESC t`. It differs between brands for the
 *   same code page, so it can be overridden per printer during calibration.
 */
data class PrinterConfig(
    val address: String,
    val name: String,
    val transport: TransportType,
    val codePage: CodePage = CodePage.PC858,
    val codePageNumber: Int = codePage.defaultEscPosNumber,
)

/**
 * A Bluetooth device shown in the printer list.
 *
 * @property transport [TransportType.BLE] for devices that only speak BLE, otherwise
 *   [TransportType.BLUETOOTH] (classic or dual mode: SPP is faster and better supported).
 */
data class BluetoothPrinter(
    val name: String,
    val address: String,
    val transport: TransportType = TransportType.BLUETOOTH,
)

/** Result of a printer search: [found] excludes devices already in [paired]. */
data class PrinterList(val paired: List<BluetoothPrinter>, val found: List<BluetoothPrinter>)

/** Everything the till needs to display the printer state. */
data class PrinterStatus(
    val code: StatusCode,
    val bluetoothAvailable: Boolean,
    val bluetoothEnabled: Boolean,
    val permissionGranted: Boolean,
    val printer: PrinterConfig?,
)

/** Result of a print request. */
sealed interface PrintOutcome {
    val jobId: String

    /** Printed, or [duplicate] = already printed / being printed under the same job id. */
    data class Printed(override val jobId: String, val duplicate: Boolean) : PrintOutcome

    data class Failed(override val jobId: String, val code: StatusCode) : PrintOutcome
}
