package com.playchess2earn.chess.chat

/**
 * What a message is allowed to contain.
 *
 * Deliberately **not** an HTML escaper. Every client renders chat as plain text
 * spans — there is no HTML sink anywhere in the path — so escaping would buy no
 * safety and would corrupt ordinary chess talk: `<3`, `a > b`, `1. e4 e5 <--`.
 * If a client ever renders chat as markup, that client escapes at its own sink;
 * the stored text stays what the person typed.
 *
 * What it does remove is the characters that let one message break the layout
 * of the room for everybody else: control characters, and the bidi overrides
 * (U+202A..U+202E, U+2066..U+2069) that reverse the direction of every line
 * drawn after them. Both fall in Unicode categories Cc and Cf, so one rule
 * covers them — spelled out here because "Cf" does not read as "the thing that
 * flips the rest of the chat backwards".
 */
object ChatContentPolicy {
    private val THREE_OR_MORE_NEWLINES = Regex("\n{3,}")

    /**
     * Trim, collapse runaway blank lines, and drop layout-breaking characters.
     *
     * Newlines and tabs are control characters too, and legitimate ones, so
     * they survive; nothing else in Cc/Cf does.
     */
    fun normalize(raw: String): String =
        raw
            .replace("\r\n", "\n")
            .filterNot { it.isLayoutBreaking() }
            .replace(THREE_OR_MORE_NEWLINES, "\n\n")
            .trim()

    fun isTooLong(
        text: String,
        maxLength: Int,
    ): Boolean = text.length > maxLength

    private fun Char.isLayoutBreaking(): Boolean {
        if (this == '\n' || this == '\t') return false

        return category == CharCategory.CONTROL || category == CharCategory.FORMAT
    }
}
