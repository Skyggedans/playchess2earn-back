package com.playchess2earn.chess.promotion

/**
 * How a winner's nickname reads on a public feed unless they opted in to being
 * named (EG-815): the first two characters, three stars, the last one —
 * "Mo***n". A short nickname keeps less of itself, so the mask never gives the
 * whole of it away: three characters keep the first and the last, one or two
 * keep the first alone.
 */
object PromotionNickname {
    fun mask(nickname: String): String =
        when {
            nickname.length >= KEEP_TWO -> nickname.take(2) + STARS + nickname.last()
            nickname.length == KEEP_ENDS -> nickname.first() + STARS + nickname.last()
            nickname.isEmpty() -> STARS
            else -> nickname.first() + STARS
        }

    private const val STARS = "***"
    private const val KEEP_TWO = 4
    private const val KEEP_ENDS = 3
}
