package bj.kudizy.pos.printing.model

/**
 * A receipt already laid out by the till (PWA). The app prints it as is: it never
 * computes totals or taxes, it only turns these blocks into printer commands.
 *
 * The same format is used by the Windows Print Connector, so a ticket looks the
 * same on every platform.
 *
 * @property jobId unique id chosen by the till. Sending the same id twice prints once;
 *   a voluntary reprint must use a new id.
 * @property widthMm paper width (80 mm = 48 columns, 58 mm = 32 columns).
 */
data class Ticket(
    val jobId: String,
    val widthMm: Int,
    val blocks: List<Block>,
)

enum class Align { LEFT, CENTER, RIGHT }

/** One element of a ticket, in print order. */
sealed interface Block {
    /** Free text, wrapped to the paper width. [size] 2 = double width and height. */
    data class Text(
        val text: String,
        val align: Align = Align.LEFT,
        val bold: Boolean = false,
        val size: Int = 1,
    ) : Block

    /** One line with [left] flushed left and [right] flushed right (item / amount). */
    data class Row(val left: String, val right: String, val bold: Boolean = false) : Block

    /** A full-width dashed line. */
    data object Separator : Block

    /** Blank lines. */
    data class Feed(val lines: Int) : Block

    /** A centered QR code, about [sizeMm] wide. */
    data class Qr(val data: String, val sizeMm: Int) : Block

    /** Feed and cut the paper (ignored by printers without a cutter). */
    data object Cut : Block
}
