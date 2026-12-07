package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.UserRole
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.Date


/** One occupied seat in a running game: who is playing, and at which board. */
interface PlayingSeatRow {
    val userId: Long
    val gameId: String
}

/** A game whose move clock runs, and the version it was saved at (EG-518). */
interface GameClockVersion {
    val id: String
    val version: Long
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

    /**
     * Every round of [gameIds], for the Tribunal archive to name each case's
     * game from (EG-576): one statement for a whole page of cases, never one
     * per case. The seats are the round's own (EG-501), the time control and
     * the stake the lobby's, read as the game history reads them, and the
     * round is dated when it ended.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT r.game_id                                                   AS "gameId",
                   r.number                                                    AS "roundNumber",
                   coalesce(r.white_player_nickname, g.white_player_nickname)  AS "whiteNickname",
                   coalesce(r.black_player_nickname, g.black_player_nickname)  AS "blackNickname",
                   l.time                                                      AS "timeBase",
                   l.time_increment                                            AS "timeIncrement",
                   l.bet                                                       AS "stake",
                   cast(extract(epoch FROM coalesce(r.ended_at, r.settled_at, g.updated_at, g.created_at)) * 1000 AS bigint)
                                                                               AS "playedAt"
              FROM game_rounds r
              JOIN games g ON g.id = r.game_id
              JOIN lobby l ON l.id = r.game_id
             WHERE r.game_id IN (:gameIds)
        """,
    )
    fun findCaseRounds(gameIds: Collection<String>): List<CaseRoundRow>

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
     * The games whose move clock runs -- [timeLimit] boards in one of
     * [statuses] with both sides' first moves made -- and the version each was
     * saved at: what the clock index is put back in step with (EG-518).
     */
    @Query(
        """
        select g.id as id, g.version as version from Game g
        where g.timeLimit = :timeLimit
          and g.status in :statuses
          and g.halfMoves >= 2
        """,
    )
    fun findClockVersions(
        timeLimit: GameTimeLimit,
        statuses: List<GameStatus>,
    ): List<GameClockVersion>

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
     * update. One that sets only columns [Game] cannot update need not clear,
     * since no merge writes those ([clearEvaluation]). None of them bumps [Game.version] -- a plain `update`, not
     * `update versioned` -- on purpose: an evaluation lands about a second after
     * every move, and bumping would refuse the next command a player computed
     * before it landed. The columns these set are all self-healing (a duration
     * is recomputed on every terminal save, an evaluation is superseded by the
     * next move and re-read fresh), so last-writer-wins on them is acceptable
     * where it would not be on the board. The series score is not left to the
     * last writer: [recountSeriesScore] counts it under the row's lock.
     */
    @IgnorableReturnValue
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Game g set g.durationMs = :durationMs where g.id = :id")
    fun updateDurationMs(id: String, durationMs: Long): Int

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

    /**
     * Clears the game row's evaluation as a rematch opens its round (EG-548).
     * The evaluation columns are not updatable through [Game], so the
     * rematch's merge no longer nulls them, and the new board would show the
     * last round's bar until its own first evaluation landed. In the
     * rematch's transaction; an evaluation of the old round arriving after it
     * finds the game on the next round and is dropped by [updateEvaluation].
     *
     * Flushes but does not clear: it writes only columns no merge can write
     * back, and a clear would detach everything the rematch has loaded.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update Game g
        set g.evaluationCp = null, g.evaluationMate = null, g.evaluationDepth = null,
            g.evaluationBestMove = null, g.evaluationEngine = null
        where g.id = :id
        """,
    )
    fun clearEvaluation(id: String): Int

    /**
     * Holds one game's row until the caller's transaction ends: a lock and
     * nothing else, the one a write of the row takes (`for no key update`).
     * Taken before [recountSeriesScore], always: by a fair-play verdict or its
     * overturn before it reads or marks a round, and by a save that recounts,
     * which holds the row already when its write changed it (EG-549). Its id,
     * or null when there is no such game.
     */
    @IgnorableReturnValue
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(nativeQuery = true, value = "select id from games where id = :id for no key update")
    fun lockRow(id: String): String?

    /**
     * Writes one game's series score, counted from its rounds by this
     * statement (EG-549): for each seat, the rounds won by the player sitting
     * there now -- `SeriesScore.winsByPlayer` in SQL, and pinned to it by
     * `SeriesScoreRecountTest`. A round is a win for the player who won it, by
     * its own seats (EG-501; a row without them, by the game's), once it has
     * reached one of [finished] and while no fair-play verdict has taken it out
     * (`annulledByCaseId`); a draw is nobody's.
     *
     * Only after [lockRow], in the same transaction. A statement counts the
     * rounds as they were committed when it began, so one that had to wait
     * for the row would write a count without the round, or the verdict, it
     * waited for. Started holding the row, it counts every round decided and
     * every verdict committed before, and nothing it counts can change until
     * the transaction ends: a round is decided, and a verdict marks one, only
     * by a transaction that holds the row.
     *
     * Flushes, so the round the caller's own save wrote is counted; does not
     * clear, as it sets only columns [Game] cannot update.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query(
        """
        update Game g
        set g.whitePlayerScore = (
                select cast(count(r) as Integer) from GameRound r, LobbyGame l
                where l.id = g.id and r.gameId = g.id and r.status in :finished and r.annulledByCaseId is null
                  and ((r.winnerSide = com.playchess2earn.chess.game.GameSide.WHITE
                          and coalesce(r.whitePlayerId, l.whitePlayer.id) = l.whitePlayer.id)
                    or (r.winnerSide = com.playchess2earn.chess.game.GameSide.BLACK
                          and coalesce(r.blackPlayerId, l.blackPlayer.id) = l.whitePlayer.id))
            ),
            g.blackPlayerScore = (
                select cast(count(r) as Integer) from GameRound r, LobbyGame l
                where l.id = g.id and r.gameId = g.id and r.status in :finished and r.annulledByCaseId is null
                  and ((r.winnerSide = com.playchess2earn.chess.game.GameSide.WHITE
                          and coalesce(r.whitePlayerId, l.whitePlayer.id) = l.blackPlayer.id)
                    or (r.winnerSide = com.playchess2earn.chess.game.GameSide.BLACK
                          and coalesce(r.blackPlayerId, l.blackPlayer.id) = l.blackPlayer.id))
            )
        where g.id = :id
        """,
    )
    fun recountSeriesScore(
        id: String,
        finished: Collection<GameStatus>,
    ): Int

    /** The series score as the row holds it now: what a save's frame carries (EG-549). */
    @Query("select new com.playchess2earn.chess.game.SeriesScoreCounters(g.whitePlayerScore, g.blackPlayerScore) from Game g where g.id = :id")
    fun findSeriesScore(id: String): SeriesScoreCounters

    /**
     * The version [id]'s row is committed at now, read past the persistence
     * context: whether the board a command was decided on has been replaced
     * since, while the command waited on a lock. Null when there is no such
     * game.
     */
    @Query("select g.version from Game g where g.id = :id")
    fun findVersionById(id: String): Long?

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
     * Whether [userId] sits at a recordable board outside tournaments whose
     * game is in one of [statuses] (passed as status names), or which was
     * accepted at or after [since] and has no game yet (GR-PRES-18).
     *
     * From the lobby, not the game, because the ready event creates the game
     * only after the accept commits: for that moment the board is the only
     * thing that says the player has sat down. A board whose round has ended
     * matches nothing, a rematch offer on it included.
     */
    @Query(
        nativeQuery = true,
        value = """
            select exists (
                select 1 from lobby l left join games g on g.id = l.id
                where l.recordable and l.status = 'ACCEPTED' and l.type <> 'TOURNAMENT'
                  and (l.white_player_id = :userId or l.black_player_id = :userId)
                  and (g.status in (:statuses) or (g.id is null and l.updated_at >= :since))
            )
        """,
    )
    fun existsLiveRecordableSeat(
        userId: Long,
        statuses: Collection<String>,
        since: Date,
    ): Boolean

    /**
     * Whether [userId] holds a seat at any board (EG-696): a board of theirs
     * still waiting for an opponent, one accepted at or after [since] that has
     * no game yet, or one whose game is in one of [statuses] (passed as status
     * names). A cancelled board holds nothing, and neither does one whose game
     * has ended.
     */
    @Query(
        nativeQuery = true,
        value = """
            select exists (
                select 1 from lobby l left join games g on g.id = l.id
                where l.status <> 'CANCELED'
                  and (l.creator_id = :userId or l.white_player_id = :userId or l.black_player_id = :userId)
                  and (
                      l.status = 'WAIT'
                      or g.status in (:statuses)
                      or (g.id is null and l.updated_at >= :since)
                  )
            )
        """,
    )
    fun existsOpenSeat(
        userId: Long,
        statuses: Collection<String>,
        since: Date,
    ): Boolean

    /**
     * Every recorded board outside [excluded] whose round is in one of
     * [statuses]: the boards the capture monitor watches (GR-PRES-17).
     *
     * The lobby's seats are the round's own: a rematch swaps them
     * ([Game.seats], EG-501). A board with an empty seat is no board to judge.
     */
    @Query(
        """
        select new com.playchess2earn.chess.game.CaptureBoard(g.id, g.currentRoundNumber, g.lobby.whitePlayer.id, g.lobby.blackPlayer.id)
        from Game g
        where g.lobby.recordable = true and g.lobby.type <> :excluded and g.status in :statuses
          and g.lobby.whitePlayer is not null and g.lobby.blackPlayer is not null
        """,
    )
    fun findCaptureBoards(
        statuses: List<GameStatus>,
        excluded: GameType,
    ): List<CaptureBoard>

    /** [id] as [findCaptureBoards] reads it; null while it is not watched. */
    @Query(
        """
        select new com.playchess2earn.chess.game.CaptureBoard(g.id, g.currentRoundNumber, g.lobby.whitePlayer.id, g.lobby.blackPlayer.id)
        from Game g
        where g.id = :id and g.lobby.recordable = true and g.lobby.type <> :excluded and g.status in :statuses
          and g.lobby.whitePlayer is not null and g.lobby.blackPlayer is not null
        """,
    )
    fun findCaptureBoard(
        id: String,
        statuses: List<GameStatus>,
        excluded: GameType,
    ): CaptureBoard?

    /**
     * Ids of rated (staked, two-player) games with at least one round in
     * [statuses], most recent first — paginated id projection for the SEO games
     * sitemap.
     *
     * A round, not the row (EG-490): the row is the round being played now, so
     * a series in its next round, or one whose last round was voided, would
     * drop out of the index along with every round it finished.
     */
    @Query(
        """
        select g.id from Game g
        where exists (select 1 from GameRound r where r.gameId = g.id and r.status in :statuses)
          and g.lobby.bet > 0
          and g.lobby.whitePlayer is not null
          and g.lobby.blackPlayer is not null
        order by coalesce(g.updatedAt, g.createdAt) desc
        """
    )
    fun findFinishedRatedIds(statuses: List<GameStatus>, pageable: Pageable): List<String>

    /** Count of [findFinishedRatedIds]' games — to size the SEO games sitemap. */
    @Query(
        """
        select count(g) from Game g
        where exists (select 1 from GameRound r where r.gameId = g.id and r.status in :statuses)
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

    /**
     * Boards in [statuses] where one of the platform's bots has the move
     * (EG-882) — what the bots' tick plays. The seat is the lobby's, which a
     * rematch swaps with the game's names.
     */
    @Query(
        """
        select g from Game g
        where g.status in :statuses
          and (
            (g.currentSide = com.playchess2earn.chess.game.GameSide.WHITE
              and exists (select 1 from User u join u.roles r where u = g.lobby.whitePlayer and r = com.playchess2earn.chess.user.UserRole.BOT))
            or (g.currentSide = com.playchess2earn.chess.game.GameSide.BLACK
              and exists (select 1 from User u join u.roles r where u = g.lobby.blackPlayer and r = com.playchess2earn.chess.user.UserRole.BOT))
          )
        """,
    )
    fun findAwaitingBotMove(statuses: List<GameStatus>): List<Game>

    /**
     * Boards where a human's offer waits on a bot's answer (EG-882): a draw or
     * a takeback on a live board in [offerStatuses], or a rematch on a
     * finished one. A bot declines them all.
     */
    @Query(
        """
        select g from Game g
        where g.offerNickname is not null
          and (g.status in :offerStatuses or g.rematchOffered = true)
          and (
            (g.offerNickname <> g.whitePlayerNickname
              and exists (select 1 from User u join u.roles r where u = g.lobby.whitePlayer and r = com.playchess2earn.chess.user.UserRole.BOT))
            or (g.offerNickname <> g.blackPlayerNickname
              and exists (select 1 from User u join u.roles r where u = g.lobby.blackPlayer and r = com.playchess2earn.chess.user.UserRole.BOT))
          )
        """,
    )
    fun findAwaitingBotAnswer(offerStatuses: List<GameStatus>): List<Game>

    /**
     * The bot game [userId] still has on, if any (EG-882): one in
     * [inProgress], or one accepted since [openedSince] whose game is not
     * there yet — the moment between the lobby row and the game it starts.
     */
    @Query(
        value = """
            SELECT l.id
            FROM lobby l
            LEFT JOIN games g ON g.id = l.id
            WHERE l.status = 'ACCEPTED'
              AND (l.white_player_id = :userId OR l.black_player_id = :userId)
              AND EXISTS (
                    SELECT 1 FROM user_roles ur
                    WHERE ur.roles = 'BOT' AND ur.user_id IN (l.white_player_id, l.black_player_id)
              )
              AND ((g.id IS NULL AND l.created_at >= :openedSince) OR g.status IN (:inProgress))
            ORDER BY l.created_at DESC
            LIMIT 1
        """,
        nativeQuery = true,
    )
    fun findActiveBotGameId(
        userId: Long,
        inProgress: List<String>,
        openedSince: Date,
    ): String?

    /**
     * Showcase boards of [variant] running (EG-882): a bot on both seats, in
     * [inProgress] or accepted since [openedSince] and not started yet.
     */
    @Query(
        value = """
            SELECT count(*)
            FROM lobby l
            LEFT JOIN games g ON g.id = l.id
            WHERE l.status = 'ACCEPTED'
              AND l.variant = :variant
              AND EXISTS (SELECT 1 FROM user_roles ur WHERE ur.roles = 'BOT' AND ur.user_id = l.white_player_id)
              AND EXISTS (SELECT 1 FROM user_roles ur WHERE ur.roles = 'BOT' AND ur.user_id = l.black_player_id)
              AND ((g.id IS NULL AND l.created_at >= :openedSince) OR g.status IN (:inProgress))
        """,
        nativeQuery = true,
    )
    fun countLiveBotShowcases(
        variant: String,
        inProgress: List<String>,
        openedSince: Date,
    ): Long
}
