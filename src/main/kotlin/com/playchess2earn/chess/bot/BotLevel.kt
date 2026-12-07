package com.playchess2earn.chess.bot

import com.playchess2earn.chess.user.User

/**
 * The three bots a player is offered (EG-882), weakest first: the account
 * each one plays as, the rating it shows (it never changes — bot games are
 * unrated), and what the engine is asked for its moves.
 *
 * [skillLevel] is Fairy-Stockfish's `Skill Level` (0-20), [depth] a cap on
 * the search (none: the movetime alone), [moveTimeMs] the longest one search
 * may take — off the bot's clock, so it stays short.
 */
enum class BotLevel(
    val nickname: String,
    val rating: Int,
    val skillLevel: Int,
    val depth: Int?,
    val moveTimeMs: Int,
) {
    EASY("bot_rookie", 1000, 1, 4, 100),
    MEDIUM("bot_knight", 1500, 8, 8, 300),
    HARD("bot_master", 2000, 17, null, 700),
    ;

    companion object {
        /** The level [bot] plays at, by its nickname; MEDIUM for a bot account no level names. */
        fun of(bot: User): BotLevel = entries.find { it.nickname == bot.nickname } ?: MEDIUM
    }
}
