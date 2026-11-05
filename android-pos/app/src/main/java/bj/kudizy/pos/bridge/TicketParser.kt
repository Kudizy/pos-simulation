package bj.kudizy.pos.bridge

import bj.kudizy.pos.printing.model.Align
import bj.kudizy.pos.printing.model.Block
import bj.kudizy.pos.printing.model.PrinterException
import bj.kudizy.pos.printing.model.StatusCode
import bj.kudizy.pos.printing.model.Ticket
import org.json.JSONException
import org.json.JSONObject

/**
 * Reads the ticket JSON sent by the till (same format as the Windows Print Connector):
 * `{ job_id, width_mm, blocks: [{ type, ... }] }`.
 *
 * Validation happens here, at the trust boundary: anything malformed is rejected with
 * [StatusCode.INVALID_TICKET] instead of printing a broken receipt.
 */
internal object TicketParser {

    fun parse(json: JSONObject): Ticket = try {
        val jobId = json.getString("job_id").also { require(it.isNotBlank()) }
        val blocks = json.getJSONArray("blocks")
        Ticket(
            jobId = jobId,
            widthMm = json.optInt("width_mm", 80),
            blocks = List(blocks.length()) { parseBlock(blocks.getJSONObject(it)) },
        )
    } catch (e: JSONException) {
        throw PrinterException(StatusCode.INVALID_TICKET, e)
    } catch (e: IllegalArgumentException) {
        throw PrinterException(StatusCode.INVALID_TICKET, e)
    }

    private fun parseBlock(b: JSONObject): Block = when (val type = b.getString("type")) {
        "text" -> Block.Text(
            text = b.getString("text"),
            align = parseAlign(b.optString("align", "left")),
            bold = b.optBoolean("bold", false),
            size = b.optInt("size", 1),
        )
        "row" -> Block.Row(left = b.optString("left"), right = b.optString("right"), bold = b.optBoolean("bold", false))
        "separator" -> Block.Separator
        "feed" -> Block.Feed(b.optInt("lines", 1))
        "qr" -> Block.Qr(data = b.getString("data"), sizeMm = b.optInt("size_mm", 20))
        "cut" -> Block.Cut
        else -> throw IllegalArgumentException("Unknown block type: $type")
    }

    private fun parseAlign(value: String) = when (value) {
        "center" -> Align.CENTER
        "right" -> Align.RIGHT
        else -> Align.LEFT
    }
}
