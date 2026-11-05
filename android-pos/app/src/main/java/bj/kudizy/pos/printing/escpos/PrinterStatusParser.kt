package bj.kudizy.pos.printing.escpos

import bj.kudizy.pos.printing.model.StatusCode

/**
 * Real-time status of an ESC/POS printer (`DLE EOT n`). The printer answers with one
 * byte per request, even while it is offline, which lets us detect paper out and an
 * open cover before sending a ticket.
 */
object PrinterStatusParser {

    /** DLE EOT 2: offline cause (cover open, paper end, error). */
    val REQUEST_OFFLINE_CAUSE = byteArrayOf(0x10, 0x04, 0x02)

    /** DLE EOT 4: paper roll sensor. */
    val REQUEST_PAPER_SENSOR = byteArrayOf(0x10, 0x04, 0x04)

    /**
     * Maps the two answers to a state, or `null` when the printer gave no usable answer
     * (some Bluetooth models ignore DLE EOT: their state is then unknown, not an error).
     */
    fun parse(offlineCause: Int?, paperSensor: Int?): StatusCode? {
        val cause = offlineCause?.takeIf(::isStatusByte)
        val paper = paperSensor?.takeIf(::isStatusByte)
        return when {
            cause == null && paper == null -> null
            cause != null && cause and 0x04 != 0 -> StatusCode.COVER_OPEN
            paper != null && paper and 0x60 != 0 -> StatusCode.PAPER_OUT
            cause != null && cause and 0x20 != 0 -> StatusCode.PAPER_OUT
            else -> StatusCode.READY
        }
    }

    /** Every status byte has bits 1 and 4 set and bits 0 and 7 cleared; anything else is noise. */
    private fun isStatusByte(b: Int): Boolean = b and 0x93 == 0x12
}
