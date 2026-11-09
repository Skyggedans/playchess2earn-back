package com.playchess2earn.chess.user


/**
 * Whether a user holds a seat at a board right now (EG-696). Boards live in the
 * `game` and `lobby` modules; this port lets the foundational `user` module
 * ask without depending on either. The implementing adapter lives in `game`,
 * which already depends on `user`.
 *
 * A board names its players by the nickname they had when they sat down, and
 * every check of who may move, resign, chat or boost compares against it. A
 * rename at the board would hand that seat to whoever takes the freed name
 * next, while the stake stays on the account that left.
 *
 * Mirrors [UserChallengePolicyProvider].
 */
fun interface UserSeatProvider {
    fun isSeated(userId: Long): Boolean
}
