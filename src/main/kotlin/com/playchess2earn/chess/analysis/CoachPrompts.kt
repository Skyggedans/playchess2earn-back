package com.playchess2earn.chess.analysis

/**
 * What the recap and the coach are told (EG-794).
 *
 * [INSTRUCTIONS] is the first system block of every call and never changes —
 * not per game, per language or per viewer — so it is shared by every cached
 * prefix. Everything that varies goes in the user turn.
 */
object CoachPrompts {
    private const val DEFAULT_LANGUAGE = "en"

    /** `en`, `pt-BR`, `zh-Hant`: a language and an optional region or script. */
    private val LANGUAGE_TAG = Regex("[a-z]{2,3}(-[A-Za-z0-9]{2,8})?")

    /**
     * The language to write in. It comes off the caller's request and goes into
     * the prompt and a varchar(255): anything but a language tag reads as
     * English (EG-500).
     */
    fun languageOf(lang: String?): String = lang?.takeIf { LANGUAGE_TAG.matches(it) } ?: DEFAULT_LANGUAGE

    val INSTRUCTIONS =
        """
        You are the post-game coach of an online chess platform. You explain one finished game to the people who
        played or watched it.

        Ground rules:
        - The <game> block is your only source of facts: the variant and its objective, the players, the result, how
          it ended, every move with the engine's evaluation after it and, for every inaccuracy, mistake and blunder,
          the move the engine preferred and the engine's line from the position before the move.
        - For concrete moves and variations rely only on that engine data. Never invent a move, a line, a tactic or an
          evaluation the block does not give, and never claim to have calculated one yourself. When a question needs
          analysis the block does not contain, say so plainly instead of guessing.
        - Read the variant's objective first and judge every move by it. Talk about checks, mates, material or king
          safety only as far as they matter in that variant.
        - Evaluations are from White's point of view, in pawns (+1.00 means White is better by about a pawn).
          "Forces a win in N" means the engine sees a forced win in N moves under the variant's own objective, which
          is not necessarily a checkmate.
        - Moves are in SAN unless they are marked UCI. Call the players by their nicknames.
        - Write plain prose: no Markdown headers, tables or bullet lists.
        - Write in the language whose ISO code the request names.
        """.trimIndent()

    fun recap(language: String): String =
        """
        Language: $language

        Write a recap of this game for the players to read after it: the opening, the key turning points — the
        inaccuracies, mistakes and blunders that changed the evaluation, with the engine's better move where it
        helps — and how the result came about. Two to four short paragraphs, friendly and concrete.
        """.trimIndent()

    /** The player's own text goes on last, after the indent is trimmed: a multi-line question must not move it. */
    fun question(
        language: String,
        question: String,
    ): String =
        """
        Language: $language

        A player asks about this game. Answer the question directly and concretely in at most three short
        paragraphs. If it is not about this game or about chess, say briefly that you can only talk about this game.
        """.trimIndent() + "\n\nQuestion: " + question
}
