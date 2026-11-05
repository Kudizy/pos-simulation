package bj.kudizy.pos.printing

import android.content.Context
import androidx.core.content.edit
import bj.kudizy.pos.printing.escpos.CodePage
import bj.kudizy.pos.printing.model.PrinterConfig
import bj.kudizy.pos.printing.model.TransportType

/** Stores the chosen printer so it survives app and phone restarts. */
class PrinterRepository(context: Context) {

    private val prefs = context.getSharedPreferences("printer", Context.MODE_PRIVATE)

    // Read on every print: a cheap in-memory lookup once SharedPreferences is loaded.
    fun get(): PrinterConfig? {
        val address = prefs.getString(KEY_ADDRESS, null) ?: return null
        val transport = TransportType.fromWire(prefs.getString(KEY_TRANSPORT, null).orEmpty()) ?: return null
        val codePage = CodePage.entries.firstOrNull { it.name == prefs.getString(KEY_CODE_PAGE, null) }
            ?: CodePage.PC858
        return PrinterConfig(
            address = address,
            name = prefs.getString(KEY_NAME, null) ?: address,
            transport = transport,
            codePage = codePage,
            codePageNumber = prefs.getInt(KEY_CODE_PAGE_NUMBER, codePage.defaultEscPosNumber),
        )
    }

    fun save(config: PrinterConfig) = prefs.edit {
        putString(KEY_ADDRESS, config.address)
        putString(KEY_NAME, config.name)
        putString(KEY_TRANSPORT, config.transport.wireName)
        putString(KEY_CODE_PAGE, config.codePage.name)
        putInt(KEY_CODE_PAGE_NUMBER, config.codePageNumber)
    }

    private companion object {
        const val KEY_ADDRESS = "address"
        const val KEY_NAME = "name"
        const val KEY_TRANSPORT = "transport"
        const val KEY_CODE_PAGE = "code_page"
        const val KEY_CODE_PAGE_NUMBER = "code_page_number"
    }
}
