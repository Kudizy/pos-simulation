package bj.kudizy.pos.printing.transport

import java.util.UUID

/**
 * Where to send ESC/POS bytes on a BLE printer, chosen from the GATT services it exposes.
 * Pure Kotlin (no Android types) so the choice is unit-tested.
 *
 * @property write characteristic receiving the ticket bytes.
 * @property notify characteristic the printer answers on (status bytes), if any.
 * @property withResponse true to wait for the printer's acknowledgement of every packet,
 *   which keeps its small buffer from overflowing.
 */
data class GattPrinterProfile(
    val write: GattCharacteristicInfo,
    val notify: GattCharacteristicInfo?,
    val withResponse: Boolean,
) {
    companion object {
        /**
         * Picks the write (and notify) characteristics: known printer services first, then
         * any vendor service with a writable characteristic. Standard Bluetooth SIG services
         * (device name, battery…) are never used, even when writable.
         *
         * @return null when the device exposes nothing a ticket can be written to.
         */
        fun pick(characteristics: List<GattCharacteristicInfo>): GattPrinterProfile? {
            val candidates = characteristics.filter { !isStandardService(it.service) }
            val write = candidates
                .filter { it.canWrite }
                .minByOrNull { serviceRank(it.service) }
                ?: return null
            val notify = candidates.filter { it.canNotify }
                .minByOrNull { if (it.service == write.service) -1 else serviceRank(it.service) }
            return GattPrinterProfile(write, notify, withResponse = write.properties and PROPERTY_WRITE != 0)
        }

        /** Splits [bytes] into BLE packets of at most [size] bytes. */
        fun packets(bytes: ByteArray, size: Int): List<ByteArray> {
            require(size > 0)
            return (bytes.indices step size).map { bytes.copyOfRange(it, minOf(it + size, bytes.size)) }
        }

        // GATT characteristic property bits (same values as BluetoothGattCharacteristic).
        const val PROPERTY_WRITE_NO_RESPONSE = 0x04
        const val PROPERTY_WRITE = 0x08
        const val PROPERTY_NOTIFY = 0x10
        const val PROPERTY_INDICATE = 0x20

        /** Services used by common Chinese BLE receipt printers, most frequent first. */
        val KNOWN_PRINTER_SERVICES: List<UUID> = listOf(
            "000018f0-0000-1000-8000-00805f9b34fb",
            "e7810a71-73ae-499d-8c15-faa9aef0c3f2",
            "49535343-fe7d-4ae5-8fa9-9fafd205e455",
            "0000ff00-0000-1000-8000-00805f9b34fb",
            "0000ffe0-0000-1000-8000-00805f9b34fb",
        ).map(UUID::fromString)

        private fun serviceRank(service: UUID): Int =
            KNOWN_PRINTER_SERVICES.indexOf(service).let { if (it < 0) KNOWN_PRINTER_SERVICES.size else it }

        /** SIG-assigned services (0x18xx on the Bluetooth base UUID); 0x18F0 is the printer one. */
        private fun isStandardService(service: UUID): Boolean {
            val text = service.toString()
            return text.startsWith("000018") && text.endsWith(BASE_UUID_SUFFIX) &&
                service != KNOWN_PRINTER_SERVICES.first()
        }

        private const val BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"
    }
}

/** A GATT characteristic as seen during service discovery. */
data class GattCharacteristicInfo(val service: UUID, val uuid: UUID, val properties: Int) {
    val canWrite: Boolean
        get() = properties and (GattPrinterProfile.PROPERTY_WRITE or GattPrinterProfile.PROPERTY_WRITE_NO_RESPONSE) != 0
    val canNotify: Boolean
        get() = properties and (GattPrinterProfile.PROPERTY_NOTIFY or GattPrinterProfile.PROPERTY_INDICATE) != 0
}
