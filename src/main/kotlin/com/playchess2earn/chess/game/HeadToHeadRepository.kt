package com.playchess2earn.chess.game

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository

/**
 * The two reads behind the head-to-head panel: the running score across every
 * meeting, and the most recent boards in detail.
 *
 * Both are projections, not entity loads — see [HeadToHeadRound] for why that
 * is a requirement rather than a tuning choice.
 *
 * The pair is matched on both seatings in one predicate. Colours swap between
 * matches, and between the rounds of one match (EG-501), so a query that only
 * looked for one arrangement would report half the history and a score that
 * never balances. The pair is matched on the lobby, which always seats the
 * same two players; who sat white in a board is the round's own record.
 */
interface HeadToHeadRepository : Repository<GameRound, GameRoundId> {
    @Query(
        """
        select new com.playchess2earn.chess.game.HeadToHeadRound(
            r.gameId,
            r.number,
            r.endedAt,
            r.winnerSide,
            coalesce(r.whitePlayerId, g.lobby.whitePlayer.id),
            r.whiteRatingDelta,
            r.whiteRatingAfter,
            r.blackRatingDelta,
            r.blackRatingAfter,
            r.annulledByCaseId
        )
        from GameRound r
            join r.game g
        where r.status in :statuses
          and ((g.lobby.whitePlayer.id = :playerId and g.lobby.blackPlayer.id = :opponentId)
            or (g.lobby.whitePlayer.id = :opponentId and g.lobby.blackPlayer.id = :playerId))
          and not exists (
            select 1 from User u join u.roles ro
            where u.id in (:playerId, :opponentId) and ro = com.playchess2earn.chess.user.UserRole.BOT
          )
        order by r.endedAt desc nulls last, r.gameId desc, r.number desc
        """
    )
    fun findBoards(
        playerId: Long,
        opponentId: Long,
        statuses: List<GameStatus>,
        pageable: Pageable,
    ): List<HeadToHeadRound>

    @Query(
        """
        select new com.playchess2earn.chess.game.HeadToHeadSeats(
            g.lobby.whitePlayer.id,
            g.lobby.whitePlayer.nickname,
            g.lobby.blackPlayer.id,
            g.lobby.blackPlayer.nickname
        )
        from Game g
        where g.id = :gameId
        """
    )
    fun findSeats(gameId: String): HeadToHeadSeats?

    @Query(
        """
        select new com.playchess2earn.chess.game.HeadToHeadOutcome(
            r.gameId,
            r.status,
            r.winnerSide,
            coalesce(r.whitePlayerId, g.lobby.whitePlayer.id),
            coalesce(r.blackPlayerId, g.lobby.blackPlayer.id),
            r.annulledByCaseId
        )
        from GameRound r
            join r.game g
        where r.status in :statuses
          and ((g.lobby.whitePlayer.id = :playerId and g.lobby.blackPlayer.id = :opponentId)
            or (g.lobby.whitePlayer.id = :opponentId and g.lobby.blackPlayer.id = :playerId))
          and not exists (
            select 1 from User u join u.roles ro
            where u.id in (:playerId, :opponentId) and ro = com.playchess2earn.chess.user.UserRole.BOT
          )
        """
    )
    fun findOutcomes(
        playerId: Long,
        opponentId: Long,
        statuses: List<GameStatus>,
    ): List<HeadToHeadOutcome>
}
