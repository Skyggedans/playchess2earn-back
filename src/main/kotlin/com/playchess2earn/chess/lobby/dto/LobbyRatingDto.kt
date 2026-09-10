package com.playchess2earn.chess.lobby.dto


/**
 * Whether a posting's games count for rating, as the client reads it.
 *
 * Derived from `LobbyGame.isRated` rather than stored: there is one definition
 * of "was this rated" and it lives on the entity. This is only its name on the
 * wire — the client had a slot for it from the beginning and nothing ever filled
 * it, so every game, staked or not, arrived labelled casual.
 */
enum class LobbyRatingDto {
    CASUAL,
    RATED,
    ;

    companion object {
        fun of(isRated: Boolean) = if (isRated) RATED else CASUAL
    }
}
