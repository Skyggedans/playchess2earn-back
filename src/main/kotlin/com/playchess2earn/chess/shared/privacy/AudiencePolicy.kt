package com.playchess2earn.chess.shared.privacy


/** Who is allowed to reach the user through a given surface (online status,
 *  challenge, messages). Shared vocabulary across settings, user, player and
 *  friend, so it lives in the foundational `shared` module. */
enum class AudiencePolicy {
    EVERYONE, FRIENDS, NOBODY;

    /**
     * Whether a viewer who [isSelf] the subject (always allowed) or [isFriend] of
     * them may see the gated surface (online status, challenge, …).
     */
    fun allows(isSelf: Boolean, isFriend: Boolean): Boolean = when (this) {
        EVERYONE -> true
        FRIENDS -> isSelf || isFriend
        NOBODY -> isSelf
    }
}
