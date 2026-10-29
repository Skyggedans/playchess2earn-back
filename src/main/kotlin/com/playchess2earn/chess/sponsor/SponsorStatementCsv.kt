package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorStatementRowDto
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * A brand's statement as a CSV file (EG-610): RFC 4180, CRLF line ends, a
 * header row, then one line per statement row in the order given.
 *
 * Text a person typed — the campaign's name, the event's, the payer's
 * nickname — is always quoted, with any quote inside doubled, so a comma or a
 * line break in a name stays inside its field. Everything else is a plain
 * value a spreadsheet reads as itself: the time in ISO-8601 UTC, the signed
 * amount as a plain decimal, `true`/`false`.
 *
 * The file opens with a UTF-8 byte order mark. Excel on Windows reads a CSV
 * in the machine's ANSI code page unless one is there, so without it every
 * non-ASCII brand or player name arrives mangled in the one application most
 * of these files are opened in (EG-633). Three bytes, and nothing else reads
 * them as content.
 *
 * Typed text that starts the way a formula does is written with a `'` in
 * front, inside its quotes. A spreadsheet runs such a cell whether it is
 * quoted or not, and the names are typed by any member who may spend and by
 * an event's organiser, while the file is opened by whoever keeps the books:
 * a campaign named `=HYPERLINK(...)` would have been a live link in their
 * sheet (EG-610). The amount is the system's own and keeps its minus sign.
 */
object SponsorStatementCsv {
    const val HEADER = "at,kind,amount,currency,campaign_id,campaign,tournament_id,tournament,payer,mixed"

    /** Every amount on the statement is a ledger amount, and the ledger is in dollars. */
    private const val CURRENCY = "USD"

    private const val LINE_END = "\r\n"

    /**
     * The UTF-8 byte order mark, so Excel on Windows reads the file as UTF-8
     * rather than as the machine's code page.
     */
    private const val BOM = "\uFEFF"

    /**
     * What a cut-short export ends with, in place of the rows it does not
     * carry.
     *
     * A quoted field on a line of its own: a spreadsheet shows it in the first
     * column as text, and nothing parsing the file can mistake it for a
     * movement. The leading `#` is not one of the leads a spreadsheet reads as
     * a formula, so it needs no defusing.
     */
    private const val TRUNCATED_LEAD = "#"

    /**
     * The statement as a file. [truncatedAt] is the time of the oldest row
     * present when older ones were left out, and null when the whole thing
     * fitted — see `SponsorStatementService.export`.
     */
    fun render(
        rows: List<SponsorStatementRowDto>,
        truncatedAt: Instant? = null,
    ): String =
        buildString {
            append(BOM).append(HEADER).append(LINE_END)

            rows.forEach { row ->
                append(
                    listOf(
                        DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(row.at).truncatedTo(ChronoUnit.SECONDS)),
                        row.kind,
                        row.amount.toPlainString(),
                        CURRENCY,
                        row.campaignId?.toString().orEmpty(),
                        quoted(row.campaignName),
                        row.tournamentId.orEmpty(),
                        quoted(row.tournamentName),
                        quoted(row.payer),
                        row.mixed.toString(),
                    ).joinToString(","),
                ).append(LINE_END)
            }

            truncatedAt?.let {
                append(
                    quoted(
                        "$TRUNCATED_LEAD This export stops at the newest ${rows.size} movements. " +
                            "Anything before ${DateTimeFormatter.ISO_INSTANT.format(it.truncatedTo(ChronoUnit.SECONDS))} " +
                            "is not in this file.",
                    ),
                ).append(LINE_END)
            }
        }

    /**
     * The download's name: `<slug>-statement.csv`, or `<slug>-statement-<campaign>.csv`
     * for one campaign.
     *
     * The slug has already matched a brand, so it is the brand's own; the
     * filter is for the header it lands in, where a quote would close the
     * parameter and a line break would start a header of its own.
     */
    fun filename(
        slug: String,
        campaignId: Long?,
    ): String {
        val safe = slug.replace(Regex("[^A-Za-z0-9_-]"), "_")

        return if (campaignId == null) "$safe-statement.csv" else "$safe-statement-$campaignId.csv"
    }

    /**
     * What a spreadsheet reads as the start of a formula: the four operators,
     * and a tab or a carriage return, which some of them skip before one.
     */
    private val FORMULA_LEAD = setOf('=', '+', '-', '@', '\t', '\r')

    /** Empty when there is nothing to say; otherwise quoted, quotes doubled, and a formula lead defused. */
    private fun quoted(text: String?): String {
        if (text == null) return ""

        val safe = if (text.firstOrNull() in FORMULA_LEAD) "'$text" else text

        return "\"" + safe.replace("\"", "\"\"") + "\""
    }
}
