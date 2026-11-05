package bj.kudizy.pos.printing.escpos

import bj.kudizy.pos.printing.model.Align
import bj.kudizy.pos.printing.model.Block
import bj.kudizy.pos.printing.model.Ticket
import java.io.ByteArrayOutputStream

/**
 * Turns a [Ticket] into ESC/POS bytes. Pure Kotlin (no Android API) so it is unit tested
 * on the JVM.
 *
 * Every line is cut or wrapped to the paper width so nothing ever overflows, whatever
 * the till sends.
 */
class EscPosEncoder(
    private val codePage: CodePage,
    private val codePageNumber: Int = codePage.defaultEscPosNumber,
) {

    fun encode(ticket: Ticket): ByteArray {
        val out = ByteArrayOutputStream()
        val columns = columnsFor(ticket.widthMm)

        out.write(INIT)
        // Many Chinese printers boot in Kanji/GB18030 mode, where accented bytes print as
        // Chinese characters: leave that mode before selecting the code page.
        out.write(CANCEL_KANJI)
        out.write(byteArrayOf(ESC, 't'.b, codePageNumber.toByte()))

        for (block in ticket.blocks) {
            when (block) {
                is Block.Text -> text(out, block, columns)
                is Block.Row -> row(out, block, columns)
                Block.Separator -> line(out, "-".repeat(columns))
                is Block.Feed -> out.write(byteArrayOf(ESC, 'd'.b, block.lines.coerceIn(0, 255).toByte()))
                is Block.Qr -> qr(out, block)
                Block.Cut -> out.write(CUT)
            }
        }
        return out.toByteArray()
    }

    private fun text(out: ByteArrayOutputStream, block: Block.Text, columns: Int) {
        val large = block.size >= 2
        out.write(byteArrayOf(ESC, 'a'.b, block.align.escPosValue))
        out.write(byteArrayOf(ESC, 'E'.b, if (block.bold) 1 else 0))
        // GS ! 0x11 = double width + double height, which halves the columns.
        out.write(byteArrayOf(GS, '!'.b, if (large) 0x11 else 0x00))
        block.text.split('\n').flatMap { wrap(it, if (large) columns / 2 else columns) }
            .forEach { line(out, it) }
        out.write(RESET_STYLE)
    }

    private fun row(out: ByteArrayOutputStream, block: Block.Row, columns: Int) {
        val right = block.right.take(columns)
        // Keep at least one space between both sides; the left side is cut if needed.
        val left = block.left.take((columns - right.length - 1).coerceAtLeast(0))
        val padding = " ".repeat((columns - left.length - right.length).coerceAtLeast(0))
        if (block.bold) out.write(byteArrayOf(ESC, 'E'.b, 1))
        line(out, left + padding + right)
        if (block.bold) out.write(byteArrayOf(ESC, 'E'.b, 0))
    }

    private fun qr(out: ByteArrayOutputStream, block: Block.Qr) {
        val data = block.data.toByteArray(Charsets.UTF_8)
        val modules = 17 + 4 * qrVersionFor(data.size)
        val dotsPerModule = (block.sizeMm * DOTS_PER_MM / modules).coerceIn(1, 16)
        val storeLength = data.size + 3

        out.write(byteArrayOf(ESC, 'a'.b, Align.CENTER.escPosValue))
        out.write(qrCommand(0x41, 0x32, 0x00)) // model 2
        out.write(qrCommand(0x43, dotsPerModule.toByte())) // module size in dots
        out.write(qrCommand(0x45, 0x31)) // error correction M (~15 %)
        out.write(byteArrayOf(GS, '('.b, 'k'.b, (storeLength and 0xFF).toByte(), (storeLength shr 8).toByte(), 0x31, 0x50, 0x30))
        out.write(data)
        out.write(qrCommand(0x51, 0x30)) // print the stored symbol
        out.write(LF.toInt())
        out.write(RESET_STYLE)
    }

    /** `GS ( k` for the QR function [fn] (cn = 0x31) with its parameters. */
    private fun qrCommand(fn: Int, vararg params: Byte): ByteArray {
        val length = params.size + 2
        return byteArrayOf(GS, '('.b, 'k'.b, length.toByte(), 0, 0x31, fn.toByte()) + params
    }

    private fun line(out: ByteArrayOutputStream, text: String) {
        out.write(codePage.encode(text))
        out.write(LF.toInt())
    }

    private val Align.escPosValue: Byte
        get() = when (this) {
            Align.LEFT -> 0
            Align.CENTER -> 1
            Align.RIGHT -> 2
        }

    companion object {
        private const val ESC: Byte = 0x1B
        private const val GS: Byte = 0x1D
        private const val FS: Byte = 0x1C
        private const val LF: Byte = 0x0A

        /** 203 dpi thermal heads print 8 dots per millimetre. */
        private const val DOTS_PER_MM = 8

        private val INIT = byteArrayOf(ESC, '@'.b)
        private val CANCEL_KANJI = byteArrayOf(FS, '.'.b)

        /** Left aligned, not bold, normal size. */
        private val RESET_STYLE = byteArrayOf(ESC, 'a'.b, 0, ESC, 'E'.b, 0, GS, '!'.b, 0)

        /** GS V 66 0: feed to the cutter then partial cut. */
        private val CUT = byteArrayOf(GS, 'V'.b, 66, 0)

        /** Byte capacity of QR versions 1..20 with error correction M. */
        private val QR_CAPACITY_M = intArrayOf(
            14, 26, 42, 62, 84, 106, 122, 152, 180, 213,
            251, 287, 331, 362, 412, 450, 504, 560, 624, 666,
        )

        fun columnsFor(widthMm: Int): Int = if (widthMm <= 58) 32 else 48

        /** Smallest QR version holding [bytes] (the printer picks the same one). */
        internal fun qrVersionFor(bytes: Int): Int =
            QR_CAPACITY_M.indexOfFirst { bytes <= it }.let { if (it < 0) 40 else it + 1 }

        /** Splits [text] into lines of at most [width] chars, breaking on spaces when possible. */
        internal fun wrap(text: String, width: Int): List<String> {
            val lines = mutableListOf<String>()
            var rest = text
            while (rest.length > width) {
                val cut = rest.lastIndexOf(' ', width).takeIf { it > 0 } ?: width
                lines += rest.substring(0, cut).trimEnd()
                rest = rest.substring(cut).trimStart()
            }
            lines += rest
            return lines
        }

        private val Char.b: Byte get() = code.toByte()
    }
}
