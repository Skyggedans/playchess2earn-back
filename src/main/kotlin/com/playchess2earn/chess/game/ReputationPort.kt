package com.playchess2earn.chess.game


/**
 * Records the reputation consequences of game outcomes. The implementing
 * adapter lives in the `reputation` module (which already depends on `game` and
 * `user`), so `game` stays free of a dependency on `reputation` — the edge
 * points the right way and no Spring Modulith cycle forms.
 */
interface ReputationPort {
    /** A player let an in-progress game go stale without resigning (−3, automatic). */
    fun recordLeftGame(nickname: String, gameId: String)
}
