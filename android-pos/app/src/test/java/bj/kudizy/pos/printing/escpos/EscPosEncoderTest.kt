package bj.kudizy.pos.printing.escpos

import bj.kudizy.pos.printing.model.Align
import bj.kudizy.pos.printing.model.Block
import bj.kudizy.pos.printing.model.StatusCode
import bj.kudizy.pos.printing.model.Ticket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EscPosEncoderTest {

    private val encoder = EscPosEncoder(CodePage.PC858)

    private fun encode(vararg blocks: Block) = encoder.encode(Ticket("job", 80, blocks.toList()))

    /** Printed text lines: control sequences (ESC @, FS ., ESC t/a/E/d n, GS ! n) removed, split on LF. */
    private fun ByteArray.printedLines(): List<String> =
        String(this, Charsets.ISO_8859_1)
            .replace(Regex("\u001B@|\u001C\\.|\u001B[taEd].|\u001D!.", RegexOption.DOT_MATCHES_ALL), "")
            .split('\n')

    private fun ByteArray.indexOf(sequence: ByteArray): Int =
        (0..size - sequence.size).firstOrNull { i -> sequence.indices.all { this[i + it] == sequence[it] } } ?: -1

    @Test
    fun `starts with init, cancel kanji and code page`() {
        val bytes = encode()
        val header = byteArrayOf(0x1B, 0x40, 0x1C, 0x2E, 0x1B, 0x74, 19)
        assertEquals(header.toList(), bytes.take(header.size))
    }

    @Test
    fun `row fills exactly 48 columns`() {
        val line = encode(Block.Row("TOTAL", "9 000 F")).printedLines().first { "TOTAL" in it }
        assertEquals(48, line.length)
        assertTrue(line.startsWith("TOTAL") && line.endsWith("9 000 F"))
    }

    @Test
    fun `row cuts the left side when too long`() {
        val line = encode(Block.Row("X".repeat(60), "RIGHT")).printedLines().first { "RIGHT" in it }
        assertEquals(48, line.length)
        assertTrue(line.endsWith(" RIGHT"))
    }

    @Test
    fun `58 mm paper uses 32 columns`() {
        val bytes = EscPosEncoder(CodePage.PC858).encode(Ticket("job", 58, listOf(Block.Separator)))
        assertTrue(bytes.printedLines().contains("-".repeat(32)))
    }

    @Test
    fun `long text is wrapped on spaces and never exceeds the width`() {
        val text = "Lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor"
        val lines = encode(Block.Text(text)).printedLines().filter { it.isNotBlank() }
        assertTrue(lines.size > 1)
        assertTrue(lines.all { it.length <= 48 })
        assertEquals(text, lines.joinToString(" "))
    }

    @Test
    fun `double size text wraps at 24 columns`() {
        assertEquals(listOf("A".repeat(24), "A".repeat(6)), EscPosEncoder.wrap("A".repeat(30), 24))
    }

    @Test
    fun `accents are encoded with the selected code page`() {
        val bytes = encode(Block.Text("é"))
        assertTrue(bytes.indexOf(byteArrayOf(0x82.toByte(), 0x0A)) >= 0)
    }

    @Test
    fun `qr code stores the data with the right length`() {
        val data = "https://verify.dgi.bj/demo/FV20261104-0001"
        val bytes = encode(Block.Qr(data, sizeMm = 25))
        val length = data.length + 3
        val store = byteArrayOf(0x1D, 0x28, 0x6B, length.toByte(), 0, 0x31, 0x50, 0x30) + data.toByteArray()
        assertTrue(bytes.indexOf(store) >= 0)
        // 42 bytes -> version 3 (29 modules); 25 mm = 200 dots -> 6 dots per module.
        assertTrue(bytes.indexOf(byteArrayOf(0x1D, 0x28, 0x6B, 3, 0, 0x31, 0x43, 6)) >= 0)
    }

    @Test
    fun `cut sends GS V 66 0`() {
        val bytes = encode(Block.Cut)
        assertEquals(listOf<Byte>(0x1D, 0x56, 66, 0), bytes.takeLast(4))
    }

    @Test
    fun `text alignment and bold are reset after each block`() {
        val bytes = encode(Block.Text("Hi", Align.CENTER, bold = true))
        assertTrue(bytes.indexOf(byteArrayOf(0x1B, 0x61, 1)) >= 0)
        assertTrue(bytes.indexOf(byteArrayOf(0x1B, 0x61, 0, 0x1B, 0x45, 0, 0x1D, 0x21, 0)) >= 0)
    }
}

class PrinterStatusParserTest {

    @Test
    fun `no answer means unknown state`() = assertNull(PrinterStatusParser.parse(null, null))

    @Test
    fun `noise is ignored`() = assertNull(PrinterStatusParser.parse(0xFF, 0x00))

    @Test
    fun `idle printer is ready`() = assertEquals(StatusCode.READY, PrinterStatusParser.parse(0x12, 0x12))

    @Test
    fun `cover open bit`() = assertEquals(StatusCode.COVER_OPEN, PrinterStatusParser.parse(0x16, 0x12))

    @Test
    fun `paper end from the roll sensor`() = assertEquals(StatusCode.PAPER_OUT, PrinterStatusParser.parse(0x12, 0x72))

    @Test
    fun `paper end from the offline cause`() = assertEquals(StatusCode.PAPER_OUT, PrinterStatusParser.parse(0x32, null))
}
