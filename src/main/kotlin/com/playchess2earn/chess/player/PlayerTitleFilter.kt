package com.playchess2earn.chess.player

/**
 * The playing titles the board's filter accepts.
 *
 * Wider than [com.playchess2earn.chess.shared.rating.PlayerTitle], which is a
 * rating tier ladder: `users.title` carries a *verified* FIDE title copied from
 * a linked lichess or chess.com account, and those include the women's titles
 * the ladder has no band for. A row badged WIM has to be reachable by a WIM
 * chip.
 *
 * A whitelist rather than free text, so the filter cannot be turned into a
 * `LIKE` oracle over an unindexed column. Unknown values are dropped rather than
 * rejected — a filter is not a command, and an old client sending a title we no
 * longer serve should narrow its results, not fail its request.
 */
object PlayerTitleFilter {
    private val ALLOWED =
        setOf("GM", "IM", "FM", "CM", "NM", "WGM", "WIM", "WFM", "WCM", "WNM")

    fun parse(values: Collection<String>): List<String> =
        values.map { it.trim().uppercase() }.filter { it in ALLOWED }.distinct()
}
