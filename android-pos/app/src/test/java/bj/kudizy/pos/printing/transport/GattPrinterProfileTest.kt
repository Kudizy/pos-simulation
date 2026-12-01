package bj.kudizy.pos.printing.transport

import bj.kudizy.pos.printing.transport.GattPrinterProfile.Companion.PROPERTY_NOTIFY
import bj.kudizy.pos.printing.transport.GattPrinterProfile.Companion.PROPERTY_WRITE
import bj.kudizy.pos.printing.transport.GattPrinterProfile.Companion.PROPERTY_WRITE_NO_RESPONSE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GattPrinterProfileTest {

    private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
    private fun char(service: String, c: String, props: Int) = GattCharacteristicInfo(uuid(service), uuid(c), props)

    private val deviceName = char("1800", "2a00", PROPERTY_WRITE) // standard service, must be ignored

    @Test
    fun `known printer service wins over other writable services`() {
        val vendor = char("abcd", "abce", PROPERTY_WRITE_NO_RESPONSE)
        val printer = char("18f0", "2af1", PROPERTY_WRITE or PROPERTY_WRITE_NO_RESPONSE)
        val notify = char("18f0", "2af0", PROPERTY_NOTIFY)
        val profile = GattPrinterProfile.pick(listOf(deviceName, vendor, notify, printer))!!
        assertEquals(printer, profile.write)
        assertEquals(notify, profile.notify)
        assertTrue(profile.withResponse) // acknowledged writes preferred when available
    }

    @Test
    fun `unknown vendor service is used when nothing better exists`() {
        val vendor = char("abcd", "abce", PROPERTY_WRITE_NO_RESPONSE)
        val profile = GattPrinterProfile.pick(listOf(deviceName, vendor))!!
        assertEquals(vendor, profile.write)
        assertNull(profile.notify)
        assertFalse(profile.withResponse)
    }

    @Test
    fun `nothing writable outside standard services gives no profile`() {
        assertNull(GattPrinterProfile.pick(listOf(deviceName, char("180f", "2a19", PROPERTY_NOTIFY))))
    }

    @Test
    fun `packets cover every byte in order`() {
        val bytes = ByteArray(45) { it.toByte() }
        val packets = GattPrinterProfile.packets(bytes, 20)
        assertEquals(listOf(20, 20, 5), packets.map { it.size })
        assertTrue(bytes.contentEquals(packets.reduce { a, b -> a + b }))
    }
}
