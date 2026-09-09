package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository

/**
 * The two reads behind the profile's detailed statistics panel.
 *
 * Both are projections rather than entity loads — see [ProfileStatsSeat] for
 * why that is not an optimisation but a requirement.
 */
interface ProfileStatsRepository : Repository<Game, String> {
    /**
     * Every finished game the user played, oldest first.
     *
     * Ordered because half the panel is about sequence — streaks, games in a
     * row, sessions — and re-sorting a few thousand rows in Kotlin to recover an
     * order the index can hand over for free is work for nothing.
     */
    @Query(
        """
        select new com.playchess2earn.chess.game.ProfileStatsSeat(
            g.id,
            coalesce(g.updatedAt, g.createdAt),
            g.winnerSide,
            g.status,
            g.lobby.bet,
            g.lobby.type,
            g.lobby.variant,
            g.lobby.timeLimit,
            g.lobby.time,
            g.lobby.timeIncrement,
            g.durationMs,
            g.lobby.whitePlayer.id,
            g.lobby.whitePlayer.nickname,
            g.lobby.blackPlayer.nickname,
            g.whiteRatingDelta,
            g.blackRatingDelta
        )
        from Game g
        where (g.lobby.whitePlayer.id = :userId or g.lobby.blackPlayer.id = :userId)
          and g.status in :statuses
        order by coalesce(g.updatedAt, g.createdAt) asc
        """
    )
    fun findSeats(userId: Long, statuses: List<GameStatus>): List<ProfileStatsSeat>
}
