package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.springframework.http.HttpStatus

/**
 * The ratings an open board seats (GR-PRES-19, EG-723).
 *
 * A board has always stored the range its creator chose — two offsets from
 * their own rating — and nothing read it, so the range on the create form was
 * a wish. It is now the board's rule: a join from outside it is refused.
 *
 * An offset at an end of the scale ([OPEN_END], where the form's slider stops)
 * leaves that side open, which is also what a board made before the rule, or
 * by a client that sends no range, has on both sides.
 *
 * A [GameType.CHALLENGE] names its opponent and is not limited.
 */
class LobbyRatingBand(
    private val creatorRating: Int,
    private val offsetMin: Int,
    private val offsetMax: Int,
    private val type: GameType,
) {
    constructor(lobby: LobbyGame) : this(
        creatorRating = lobby.creator.rating,
        offsetMin = lobby.ratingRangeMin,
        offsetMax = lobby.ratingRangeMax,
        type = lobby.type,
    )

    /** The lowest and highest rating seated, null where that side is open. */
    fun bounds(): Pair<Int?, Int?> {
        if (type == GameType.CHALLENGE) return null to null

        return (if (offsetMin <= -OPEN_END) null else creatorRating + offsetMin) to
            (if (offsetMax >= OPEN_END) null else creatorRating + offsetMax)
    }

    fun admits(rating: Int): Boolean {
        val (lowest, highest) = bounds()

        return (lowest == null || rating >= lowest) && (highest == null || rating <= highest)
    }

    /** Throws 403 [ApiErrorCode.RATING_OUT_OF_RANGE] for a [rating] the board does not seat. */
    fun requireAdmits(rating: Int) {
        if (admits(rating)) return

        val (lowest, highest) = bounds()

        throw CodedApiException(
            HttpStatus.FORBIDDEN,
            ApiErrorCode.RATING_OUT_OF_RANGE,
            when {
                lowest != null && highest != null -> "This game is open to ratings $lowest–$highest"
                lowest != null -> "This game is open to ratings from $lowest"
                else -> "This game is open to ratings up to $highest"
            },
        )
    }

    companion object {
        /** Where the create form's slider stops, either way: "anyone" on that side. */
        const val OPEN_END = 750
    }
}
