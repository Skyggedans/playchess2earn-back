package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.UserRole
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.math.BigDecimal
import java.util.Date


/** One occupied seat in a running game: who is playing, and at which board. */
interface PlayingSeatRow {
    val userId: Long
    val gameId: String
}


interface GameRepository : JpaRepository<Game, String> {
    /**
     * The two players, the result and the settled money for one game.
     *
     * A constructor expression, so a caller outside this module gets scalars
     * instead of the whole entity graph — see [SettledGameParties]. The round is
     * the one the row is on: the row holds only that round's settlement.
     */
    @Query(
        """
        select new com.playchess2earn.chess.game.SettledGameParties(
            g.id, g.whitePlayerNickname, g.blackPlayerNickname, g.winnerSide,
            g.stakeAmount, g.rakeAmount, g.settled, g.currentRoundNumber
        )
        from Game g
        where g.id = :gameId
        """
    )
    fun findSettledParties(gameId: String): SettledGameParties?

    /**
     * The rounds of [gameId] that settled a result in [statuses], latest first
     * — read from each round's own record, not from the `games` row, which
     * holds only the current round's and is cleared when a rematch opens the
     * next one (EG-434). Only rounds whose ledger moved (`settled = true`); an
     * aborted round is left out by its status, so a refunded round 2 does not
     * hide the round 1 a cheat won. The winner is the round's, too: during
     * round 2 the row has none. So are the players: every rematch swaps the
     * colours (EG-501), and the row is seated as the round being played now.
     */
    @Query(
        """
        select new com.playchess2earn.chess.game.SettledGameParties(
            g.id,
            coalesce(r.whitePlayerNickname, g.whitePlayerNickname),
            coalesce(r.blackPlayerNickname, g.blackPlayerNickname),
            r.winnerSide, r.stakeAmount, r.rakeAmount, r.settled,
            r.number, r.whiteRatingDelta, r.blackRatingDelta
        )
        from GameRound r join r.game g
        where g.id = :gameId
          and r.settled = true
          and r.status in :statuses
        order by r.number desc
        """,
    )
    fun findSettledRounds(
        gameId: String,
        statuses: List<GameStatus>,
        pageable: Pageable,
    ): List<SettledGameParties>

    /**
     * What round [roundNumber] of [gameId] settled for, when it reached a result
     * in [statuses] — the round a fair-play case names (EG-489), whether or not
     * it was the latest. Settled or not: a verdict that refunds nothing says
     * why. Its players and its rating change are its own, since every rematch
     * swaps the colours (EG-501).
     */
    @Query(
        """
        select new com.playchess2earn.chess.game.SettledGameParties(
            g.id,
            coalesce(r.whitePlayerNickname, g.whitePlayerNickname),
            coalesce(r.blackPlayerNickname, g.blackPlayerNickname),
            r.winnerSide, r.stakeAmount, r.rakeAmount, r.settled,
            r.number, r.whiteRatingDelta, r.blackRatingDelta
        )
        from GameRound r join r.game g
        where g.id = :gameId
          and r.number = :roundNumber
          and r.status in :statuses
        """,
    )
    fun findSettledRound(
        gameId: String,
        roundNumber: Int,
        statuses: List<GameStatus>,
    ): SettledGameParties?

    fun findAllByStatusIn(status: List<GameStatus>): List<Game>

    /**
     * Ids of in-progress games (pass the isInProgress statuses) not updated since
     * [threshold] — the input to the stale-game abandon sweep.
     */
    @Query(
        """
        select g.id from Game g
        where g.status in :statuses
          and g.updatedAt < :threshold
        """
    )
    fun findStaleInProgressIds(statuses: List<GameStatus>, threshold: Date): List<String>

    /**
     * The live feed. A board of the platform's own service accounts — the
     * deploy canary — is not one to watch; see [UserRole.SERVICE].
     */
    @Query(
        """
        select g from Game g
        where g.status in :statuses
          and not exists (select 1 from User u join u.roles r where u = g.lobby.whitePlayer and r = com.playchess2earn.chess.user.UserRole.SERVICE)
          and not exists (select 1 from User u join u.roles r where u = g.lobby.blackPlayer and r = com.playchess2earn.chess.user.UserRole.SERVICE)
        order by (g.lobby.bet + g.lobby.commission) desc, g.updatedAt desc
        """
    )
    fun findTopRunning(statuses: List<GameStatus>, pageable: Pageable): List<Game>

    /**
     * The Watch hub's server-side listing: running money boards, filtered and
     * paged.
     *
     * Separate from [findTopRunning] rather than an extension of it. That one
     * feeds a broadcast to every anonymous visitor and is deliberately capped at
     * a handful of boards ranked by `bet + commission`, where commission is a
     * priority boost the creator paid for. This one is a per-request read, so it
     * pages instead of capping, and ranks on the stake alone -- the number the
     * filters are expressed in.
     *
     * The joins are spelled out on purpose. Writing `g.lobby.whitePlayer.rating`
     * inline makes Hibernate emit an INNER JOIN, which silently drops every
     * board whose player association has not been set -- the same class of bug
     * as an untyped null reaching a string function.
     */
    @Query(
        value = """
        select g from Game g
        left join g.lobby.whitePlayer wp
        left join g.lobby.blackPlayer bp
        where g.status in :statuses
          and g.lobby.bet > 0
          and (:variant is null or g.lobby.variant = :variant)
          and (:poolMin is null or g.lobby.bet * 2 >= :poolMin)
          and (:poolMax is null or g.lobby.bet * 2 <= :poolMax)
          and (:ratingMin is null or (coalesce(wp.rating, 0) + coalesce(bp.rating, 0)) / 2 >= :ratingMin)
        order by g.lobby.bet desc, g.updatedAt desc
        """,
        countQuery = """
        select count(g) from Game g
        left join g.lobby.whitePlayer wp
        left join g.lobby.blackPlayer bp
        where g.status in :statuses
          and g.lobby.bet > 0
          and (:variant is null or g.lobby.variant = :variant)
          and (:poolMin is null or g.lobby.bet * 2 >= :poolMin)
          and (:poolMax is null or g.lobby.bet * 2 <= :poolMax)
          and (:ratingMin is null or (coalesce(wp.rating, 0) + coalesce(bp.rating, 0)) / 2 >= :ratingMin)
        """,
    )
    fun findLive(
        statuses: List<GameStatus>,
        variant: GameVariant?,
        poolMin: BigDecimal?,
        poolMax: BigDecimal?,
        ratingMin: Int?,
        pageable: Pageable,
    ): Page<Game>

    /**
     * How many boards [findTopRunning] is sampling from.
     *
     * The same predicate on purpose: the hub's masthead reports this number as
     * "N live boards" beside a grid drawn from that snapshot, and a count with a
     * different filter would describe a different platform than the one on
     * screen.
     */
    @Query(
        """
        select count(g) from Game g
        where g.status in :statuses
          and not exists (select 1 from User u join u.roles r where u = g.lobby.whitePlayer and r = com.playchess2earn.chess.user.UserRole.SERVICE)
          and not exists (select 1 from User u join u.roles r where u = g.lobby.blackPlayer and r = com.playchess2earn.chess.user.UserRole.SERVICE)
        """
    )
    fun countRunning(statuses: List<GameStatus>): Long

    fun findAllByLobbyCreatorIdAndStatusInOrderByUpdatedAtDesc(
        creatorId: Long, status: List<GameStatus>
    ): List<Game>

    /**
     * The games [userId] plays or played, from either seat, in [statuses] —
     * the finished ones for their history, the in-progress ones for the
     * presence service's grace windows and the running-games list.
     *
     * Written out, not derived: the derived name this replaced
     * (`findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusIn…`) reads as
     * `white = ? OR (black = ? AND status IN ?)`, so every game a player had
     * ever played as white came back as live (GR-PRES-10).
     */
    @Query(
        """
        select g from Game g
        where (g.lobby.whitePlayer.id = :userId or g.lobby.blackPlayer.id = :userId)
          and g.status in :statuses
        order by g.updatedAt desc
        """,
    )
    fun findAllOfPlayer(
        userId: Long,
        statuses: List<GameStatus>,
    ): List<Game>

    /**
     * The requested games the caller actually played in.
     *
     * The filter is in the query rather than after it: the ids arrive from a
     * client-side view of the caller's own history, and one that has gone stale
     * — or been edited — must come back with fewer games, never with somebody
     * else's.
     */
    @Query(
        """
        select g from Game g
        where g.id in :ids
          and (g.lobby.whitePlayer.id = :userId or g.lobby.blackPlayer.id = :userId)
        """
    )
    fun findOwnedByIds(ids: Collection<String>, userId: Long): List<Game>

    /** Total engaged play time (ms) across the user's games in one of [statuses]. */
    @Query(
        """
        select coalesce(sum(g.durationMs), 0) from Game g
        where (g.lobby.whitePlayer.id = :userId or g.lobby.blackPlayer.id = :userId)
          and g.status in :statuses
        """
    )
    fun sumPlayedMs(userId: Long, statuses: List<GameStatus>): Long

    /** Number of the user's games in one of [statuses]. */
    @Query(
        """
        select count(g) from Game g
        where (g.lobby.whitePlayer.id = :userId or g.lobby.blackPlayer.id = :userId)
          and g.status in :statuses
        """
    )
    fun countByUserAndStatuses(userId: Long, statuses: List<GameStatus>): Long

    /** Terminal games missing a computed [Game.durationMs] — input to the backfill. */
    @Query(
        """
        select g from Game g
        where g.durationMs is null
          and g.status in :statuses
        """
    )
    fun findMissingDuration(statuses: List<GameStatus>): List<Game>

    /**
     * Sets only [Game.durationMs] for one game (backfill). A targeted bulk update
     * so it doesn't touch the `@UpdateTimestamp` `updatedAt`, which history uses
     * as the game's played-at date.
     *
     * Every `update Game` here flushes before and clears after (the
     * architecture test `GameAggregateWriteBoundaryTest` holds them to it): the
     * flush lands any entity edits made just before, and the clear leaves no
     * snapshot in the context that a later merge could write back over the
     * update. None of them bumps [Game.version] -- a plain `update`, not
     * `update versioned` -- on purpose: an evaluation lands about a second after
     * every move, and bumping would refuse the next command a player computed
     * before it landed. The columns these set are all self-healing (a duration
     * is recomputed on every terminal save, an evaluation is superseded by the
     * next move and re-read fresh, series counters are re-raised at boot), so
     * last-writer-wins on them is acceptable where it would not be on the board.
     */
    @IgnorableReturnValue
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Game g set g.durationMs = :durationMs where g.id = :id")
    fun updateDurationMs(id: String, durationMs: Long): Int

    /**
     * Ids of matches whose series counters disagree with the decisive rounds
     * they hold — one win per round in [statuses] with a winner — among the
     * matches that could have been undercounted at all: those with a round won
     * by resignation or checkmate. See [SeriesScoreBackfill]. Ids only:
     * the caller re-reads what it needs, and a Game brings its whole move list.
     */
    @Query(
        """
        select g.id from Game g
        where exists (
                select 1 from GameRound d
                where d.gameId = g.id and d.winnerSide is not null
                  and d.status in (com.playchess2earn.chess.game.GameStatus.RESIGN,
                                   com.playchess2earn.chess.game.GameStatus.FINISH)
            )
          and (
            g.whitePlayerScore <> (
                select count(r) from GameRound r
                where r.gameId = g.id and r.status in :statuses
                  and r.winnerSide = com.playchess2earn.chess.game.GameSide.WHITE
            )
            or g.blackPlayerScore <> (
                select count(r) from GameRound r
                where r.gameId = g.id and r.status in :statuses
                  and r.winnerSide = com.playchess2earn.chess.game.GameSide.BLACK
            )
          )
        """,
    )
    fun findMiscountedSeriesScore(statuses: List<GameStatus>): List<String>

    /**
     * The engine's evaluation of one move, written where it belongs and nowhere
     * else. The columns are not updatable through [GameMove], so the game
     * snapshot `saveGame` merges back — which cascades to every move — cannot
     * write an older value over this one (EG-457). No clear: the moves in the
     * context keep their stale copy, which nothing can write back any more.
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update GameMove m
        set m.evaluationCp = :cp, m.evaluationMate = :mate, m.evaluationDepth = :depth,
            m.evaluationBestMove = :bestMove, m.evaluationEngine = :engine
        where m.gameId = :gameId and m.roundNumber = :roundNumber and m.number = :number
        """,
    )
    fun updateMoveEvaluation(
        gameId: String,
        roundNumber: Int,
        number: Int,
        cp: Int?,
        mate: Int?,
        depth: Int?,
        bestMove: String?,
        engine: String?,
    )

    /**
     * Stamps the round's moves that were played before its recording started
     * with their offset into the video, clamped at zero; a move that already has
     * one keeps it. Targeted for the same reason as [updateMoveEvaluation].
     */
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update GameMove m
        set m.videoOffsetMs = case when m.time > :startedAtMs then m.time - :startedAtMs else 0 end
        where m.gameId = :gameId and m.roundNumber = :roundNumber and m.videoOffsetMs is null
        """,
    )
    fun backfillVideoOffsets(
        gameId: String,
        roundNumber: Int,
        startedAtMs: Long,
    )

    /**
     * Sets only the game row's evaluation columns, and only while the game is
     * still on [roundNumber] — the evaluation arrives asynchronously, after the
     * round it describes may have been replaced. Targeted for a stronger reason
     * than [updateDurationMs]: the analysis path used to write the whole row
     * back from a snapshot loaded a few milliseconds earlier, overwriting any
     * move, resignation or timeout that had committed in between.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        update Game g
        set g.evaluationCp = :cp, g.evaluationMate = :mate, g.evaluationDepth = :depth,
            g.evaluationBestMove = :bestMove, g.evaluationEngine = :engine
        where g.id = :id and g.currentRoundNumber = :roundNumber
        """,
    )
    fun updateEvaluation(
        id: String,
        roundNumber: Int,
        cp: Int?,
        mate: Int?,
        depth: Int?,
        bestMove: String?,
        engine: String?,
    ): Int

    /** Sets only the series counters of one game (backfill); see [updateDurationMs] for why targeted. */
    @IgnorableReturnValue
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Game g set g.whitePlayerScore = :white, g.blackPlayerScore = :black where g.id = :id")
    fun updateSeriesScore(
        id: String,
        white: Int,
        black: Int,
    ): Int

    /** Games with one of [statuses] that involve any of [userIds] as a player. */
    @Query(
        """
        select g from Game g
        where g.status in :statuses
          and (g.lobby.whitePlayer.id in :userIds or g.lobby.blackPlayer.id in :userIds)
        """
    )
    fun findGamesForPlayers(userIds: Collection<Long>, statuses: List<GameStatus>): List<Game>

    /**
     * Every seat currently occupied in a game in one of [statuses] (passed as
     * status names), as the player and the board they are sitting at.
     *
     * The board id is what the catalog's Watch action needs; without it a row
     * knows a player is playing but not what to open. A player at two boards
     * yields two rows and the caller keeps whichever it saw last — which board a
     * "watch this player" action lands on is arbitrary either way.
     */
    @Query(
        nativeQuery = true,
        value = """
            select l.white_player_id as "userId", g.id as "gameId"
            from lobby l join games g on g.id = l.id
            where g.status in (:statuses) and l.white_player_id is not null
              and not exists (select 1 from user_roles ur where ur.user_id = l.white_player_id and ur.roles = 'SERVICE')
            union all
            select l.black_player_id as "userId", g.id as "gameId"
            from lobby l join games g on g.id = l.id
            where g.status in (:statuses) and l.black_player_id is not null
              and not exists (select 1 from user_roles ur where ur.user_id = l.black_player_id and ur.roles = 'SERVICE')
        """,
    )
    fun findPlayingSeats(statuses: Collection<String>): List<PlayingSeatRow>

    /**
     * Rated (staked, two-player) finished games in play order — the input to the
     * one-time Glicko-2 history backfill.
     */
    @Query(
        """
        select g from Game g
        where g.status in :statuses
          and g.lobby.bet > 0
          and g.lobby.whitePlayer is not null
          and g.lobby.blackPlayer is not null
        order by coalesce(g.updatedAt, g.createdAt) asc
        """
    )
    fun findRatedFinishedChronological(statuses: List<GameStatus>): List<Game>

    /**
     * Ids of finished, rated (staked, two-player) games, most recent first —
     * paginated id projection for the SEO games sitemap.
     */
    @Query(
        """
        select g.id from Game g
        where g.status in :statuses
          and g.lobby.bet > 0
          and g.lobby.whitePlayer is not null
          and g.lobby.blackPlayer is not null
        order by coalesce(g.updatedAt, g.createdAt) desc
        """
    )
    fun findFinishedRatedIds(statuses: List<GameStatus>, pageable: Pageable): List<String>

    /** Count of finished, rated games — to size the SEO games sitemap. */
    @Query(
        """
        select count(g) from Game g
        where g.status in :statuses
          and g.lobby.bet > 0
          and g.lobby.whitePlayer is not null
          and g.lobby.blackPlayer is not null
        """
    )
    fun countFinishedRated(statuses: List<GameStatus>): Long

    /**
     * Nicknames [nickname] faced (as either colour) in games updated on/after
     * [since] — the Tribunal's 90-day reviewer-exclusion set. May contain nulls
     * (a missing opponent side); the caller filters them out.
     */
    @Query(
        """
        select case when g.whitePlayerNickname = :nickname then g.blackPlayerNickname
                    else g.whitePlayerNickname end
        from Game g
        where (g.whitePlayerNickname = :nickname or g.blackPlayerNickname = :nickname)
          and g.updatedAt >= :since
        """
    )
    fun findOpponentNicknamesSince(nickname: String, since: Date): List<String?>
}