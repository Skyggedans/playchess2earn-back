package com.playchess2earn.chess.kickstarter

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Reads the per-tag results copied out of Kickstarter's referral dashboard
 * (EG-875): `refTag`, `pledges`, `amount`, and optionally `dropped_pledges`,
 * `dropped_amount`, `min_tier_pledges`, `min_tier_amount`. Header names are
 * matched loosely (case, `_`, `-` and spaces ignored) and in any order;
 * amounts may carry `$` and thousands commas and are read into cents, rounding
 * down. A bad line is refused with its number rather than skipped, and a tag
 * listed twice is refused rather than summed.
 */
object KickstarterResultsCsv {
    private val REQUIRED = listOf("reftag", "pledges", "amount")

    fun parse(text: String): List<TagResult> {
        val lines = text.lines().filter { it.isNotBlank() }

        require(lines.isNotEmpty()) { "The file is empty" }

        val header = KickstarterResultsCsvCells.of(lines.first()).map(::key)
        val missing = REQUIRED.filter { it !in header && !(it == "reftag" && "tag" in header) }

        require(missing.isEmpty()) { "Missing column(s): ${missing.joinToString { if (it == "reftag") "refTag" else it }}" }

        fun index(name: String): Int? = header.indexOf(name).takeIf { it >= 0 }

        val tagAt = index("reftag") ?: index("tag")!!
        val pledgesAt = index("pledges")!!
        val amountAt = index("amount")!!

        val rows =
            lines.drop(1).mapIndexed { offset, line ->
                val number = offset + 2
                val cells = KickstarterResultsCsvCells.of(line)

                fun cell(at: Int?): String? = at?.let { cells.getOrNull(it)?.trim()?.ifEmpty { null } }

                try {
                    TagResult(
                        tag = requireNotNull(cell(tagAt)) { "no tag" }.lowercase(),
                        pledges = cell(pledgesAt)!!.toInt(),
                        amountCents = cents(cell(amountAt)!!),
                        droppedCents = cell(index("droppedamount"))?.let(::cents) ?: 0,
                        minTierCents = cell(index("mintieramount"))?.let(::cents) ?: 0,
                        droppedPledges = cell(index("droppedpledges"))?.toInt() ?: 0,
                        minTierPledges = cell(index("mintierpledges"))?.toInt() ?: 0,
                    )
                } catch (e: RuntimeException) {
                    throw IllegalArgumentException("Cannot read line $number: ${e.message ?: "bad value"}")
                }
            }

        val repeated = rows.groupBy { it.tag }.filterValues { it.size > 1 }.keys

        require(repeated.isEmpty()) { "Tag(s) listed more than once: ${repeated.joinToString()}" }

        return rows
    }

    private fun key(header: String): String = header.lowercase().filter { it.isLetterOrDigit() }

    private fun cents(amount: String): Long =
        BigDecimal(amount.replace("$", "").replace(",", "").trim())
            .movePointRight(2)
            .setScale(0, RoundingMode.DOWN)
            .longValueExact()
            .also { require(it >= 0) { "negative amount" } }
}

/** One CSV line, honouring double quotes and doubled quotes inside them. */
object KickstarterResultsCsvCells {
    fun of(line: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var isQuoted = false
        var at = 0

        while (at < line.length) {
            val char = line[at]

            when {
                char == '"' && isQuoted && line.getOrNull(at + 1) == '"' -> {
                    current.append('"')
                    at++
                }

                char == '"' -> {
                    isQuoted = !isQuoted
                }

                char == ',' && !isQuoted -> {
                    out += current.toString()
                    current.clear()
                }

                else -> {
                    current.append(char)
                }
            }

            at++
        }

        out += current.toString()

        return out
    }
}
