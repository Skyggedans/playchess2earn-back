package com.playchess2earn.chess.user

import com.playchess2earn.chess.user.dto.UserWinnerBadgeDto

/**
 * The winner badges a player's public profile shows (EG-763): a paid place
 * on a brand's sponsored event, for a brand the player let show it.
 * Brands, their events and the consent live in the `sponsor` module; this
 * port lets the foundational `user` module ask without depending on it. The
 * implementing adapter lives in `sponsor`, which already depends on `user`.
 *
 * Empty when the player has none to show.
 *
 * Mirrors [UserSponsorProvider].
 */
fun interface UserWinnerBadgeProvider {
    fun winnerBadgesFor(userId: Long): List<UserWinnerBadgeDto>
}
