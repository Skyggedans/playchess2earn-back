package com.playchess2earn.chess.user

import com.playchess2earn.chess.user.dto.UserSponsorDto

/**
 * The brand a player acts for, as their public profile names it (EG-756).
 * Brands live in the `sponsor` module; this port lets the foundational `user`
 * module ask without depending on it. The implementing adapter lives in
 * `sponsor`, which already depends on `user`.
 *
 * Null when the player acts for no brand the world may see.
 *
 * Mirrors [UserSeatProvider].
 */
fun interface UserSponsorProvider {
    fun sponsorFor(userId: Long): UserSponsorDto?
}
