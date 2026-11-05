package bj.kudizy.pos.printing.escpos

/**
 * Single-byte character tables supported by the test printers, used to print French
 * accents. Tables are embedded instead of relying on `java.nio.charset`, because
 * Android does not guarantee the IBM charsets.
 *
 * @property defaultEscPosNumber `n` of `ESC t n` on Epson-compatible printers. Some
 *   brands use another number: it can be overridden in [bj.kudizy.pos.printing.model.PrinterConfig].
 */
enum class CodePage(val defaultEscPosNumber: Int, highTable: String) {
    PC850(2, CP850_HIGH),

    /** PC850 with the euro sign at 0xD5 (in place of the dotless i). */
    PC858(19, CP850_HIGH.replaceRange(0x55, 0x56, "€")),

    WPC1252(16, CP1252_HIGH);

    // Reverse lookup: Unicode char -> byte (0x80..0xFF).
    private val highBytes: Map<Char, Byte> = highTable
        .mapIndexedNotNull { i, c -> if (c == UNDEFINED) null else c to (0x80 + i).toByte() }
        .toMap()

    /** Encodes [text]; characters missing from the table get a close ASCII fallback or `?`. */
    fun encode(text: String): ByteArray {
        val out = ArrayList<Byte>(text.length)
        for (c in text) {
            when {
                c.code < 0x80 -> out.add(c.code.toByte())
                c in highBytes -> out.add(highBytes.getValue(c))
                else -> FALLBACKS[c]?.forEach { out.add(it.code.toByte()) } ?: out.add('?'.code.toByte())
            }
        }
        return out.toByteArray()
    }
}

private const val UNDEFINED = '￿'

/** CP850, bytes 0x80..0xFF (16 per line). */
private const val CP850_HIGH =
    "ÇüéâäàåçêëèïîìÄÅ" +
        "ÉæÆôöòûùÿÖÜø£Ø×ƒ" +
        "áíóúñÑªº¿®¬½¼¡«»" +
        "░▒▓│┤ÁÂÀ©╣║╗╝¢¥┐" +
        "└┴┬├─┼ãÃ╚╔╩╦╠═╬¤" +
        "ðÐÊËÈıÍÎÏ┘┌█▄¦Ì▀" +
        "ÓßÔÒõÕµþÞÚÛÙýÝ¯´" +
        "­±‗¾¶§÷¸°¨·¹³²■ "

/** Windows-1252, bytes 0x80..0xFF: 0x80..0x9F specific, 0xA0..0xFF identical to Latin-1. */
private val CP1252_HIGH: String =
    "€￿‚ƒ„…†‡ˆ‰Š‹Œ￿Ž￿" +
        "￿‘’“”•–—˜™š›œ￿žŸ" +
        (0xA0..0xFF).joinToString("") { it.toChar().toString() }

/** Typographic characters the till may send that some tables lack. */
private val FALLBACKS: Map<Char, String> = mapOf(
    '‘' to "'", '’' to "'", '‚' to ",", '“' to "\"", '”' to "\"", '„' to "\"",
    '–' to "-", '—' to "-", '…' to "...", '•' to "-",
    ' ' to " ", ' ' to " ", '€' to "EUR", 'Œ' to "OE", 'œ' to "oe",
)
