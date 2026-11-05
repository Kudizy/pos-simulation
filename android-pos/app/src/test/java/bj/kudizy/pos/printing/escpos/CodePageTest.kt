package bj.kudizy.pos.printing.escpos

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset

class CodePageTest {

    /** The embedded tables must match the JDK charsets byte for byte. */
    @Test
    fun `embedded tables match the JDK charsets`() {
        val pairs = mapOf(
            CodePage.PC850 to "IBM850",
            CodePage.PC858 to "IBM00858",
            CodePage.WPC1252 to "windows-1252",
        )
        for ((codePage, charsetName) in pairs) {
            val charset = Charset.forName(charsetName)
            for (byte in 0x80..0xFF) {
                val char = String(byteArrayOf(byte.toByte()), charset)
                if (char == "�" || char.length != 1) continue // undefined in this charset
                assertArrayEquals("$codePage, byte 0x${byte.toString(16)} ($char)",
                    byteArrayOf(byte.toByte()), codePage.encode(char))
            }
        }
    }

    @Test
    fun `french accents use the PC858 bytes`() {
        assertArrayEquals(
            byteArrayOf(0x82.toByte(), 0x8A.toByte(), 0x85.toByte(), 0x87.toByte(), 0x90.toByte()),
            CodePage.PC858.encode("éèàçÉ"),
        )
    }

    @Test
    fun `unsupported characters fall back to ascii`() {
        assertEquals("'-...?", String(CodePage.PC850.encode("’–…✓"), Charsets.US_ASCII))
        assertEquals("EUR", String(CodePage.PC850.encode("€"), Charsets.US_ASCII))
        assertArrayEquals(byteArrayOf(0xD5.toByte()), CodePage.PC858.encode("€"))
    }
}
