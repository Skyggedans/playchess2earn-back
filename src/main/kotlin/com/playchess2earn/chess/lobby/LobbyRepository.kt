package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.shared.chess.GameType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.Date

interface LobbyRepository :
    JpaRepository<LobbyGame, String>,
    LobbyRowLock {
    /**
     * The game's place in the waiting list, ranked by the priority bid.
     *
     * The tiebreaker is not decoration. `commission` is zero for almost every
     * waiting game, so ordering by it alone left `ROW_NUMBER()` free to number
     * equal rows however the plan happened to read them — the lobby showed
     * ranks running 1, 2, 3, 4, 24, 22, 21 down a page. Newest-first breaks the
     * tie because that is the list's own default ordering, so on the view most
     * people see the numbers and the rows agree; `id` settles the rest. The list
     * is ordered by the same three keys — see [LobbyListOrder].
     */
    @Query(
        value = """
            SELECT pos FROM (SELECT l.*, ROW_NUMBER() OVER (
                ORDER BY l.commission DESC, l.created_at DESC, l.id
            ) AS pos
            FROM lobby l WHERE l.status = :status AND l.type = 'PUBLIC') AS ranked WHERE ranked.id = :lobbyId
        """,
        nativeQuery = true,
    )
    fun findPosition(
        @Param("lobbyId") lobbyId: String,
        @Param("status") status: String,
    ): Int?

    /**
     * One page of the public lobby, in a total order: the paid boost, then the
     * viewer's own choice from [pageable], then newest first and the id.
     *
     * The order is built here, not in the query, because the viewer's choice
     * sits in the middle of it — and here every caller gets the whole of it.
     * The query used to end in `ORDER BY l.commission desc` alone, which is no
     * order at all for the waiting games nobody has boosted, and a page break
     * could show one of them twice and another never (EG-374).
     */
    fun filter(
        pageable: Pageable,
        filter: LobbyFilterDto,
    ): Page<LobbyGame> = filterInGivenOrder(LobbyListOrder.of(pageable), filter)

    /**
     * [filter]'s query, ordered by [pageable]'s sort and nothing else — a total
     * order only once [LobbyListOrder] has made it one. Call [filter];
     * `LobbyListOrderTest` fails on any other caller.
     */
    @Query(
        value = """
            SELECT l
            FROM LobbyGame l
            WHERE l.type = com.playchess2earn.chess.shared.chess.GameType.PUBLIC
                AND (:#{#filter.status == null} = true or l.status = :#{#filter.status})
                AND (:#{#filter.variant == null} = true or l.variant = :#{#filter.variant})
                AND (:#{#filter.speed == null} = true
                    or (:#{#filter.speed?.name() == 'CORRESPONDENCE'} = true
                        and l.timeLimit = com.playchess2earn.chess.shared.chess.GameTimeLimit.UNLIMITED)
                    or (:#{#filter.speed != null and #filter.speed.name() != 'CORRESPONDENCE'} = true
                        and l.timeLimit <> com.playchess2earn.chess.shared.chess.GameTimeLimit.UNLIMITED
                        and (l.time + 40 * l.timeIncrement) >= :#{#filter.speed?.minEstimatedMs}
                        and (l.time + 40 * l.timeIncrement) < :#{#filter.speed?.maxEstimatedMs}))
                AND (:#{#filter.time == null} = true or l.time = :#{#filter.time})
                AND (:#{#filter.timeIncrement == null} = true or l.timeIncrement = :#{#filter.timeIncrement})
                AND (:#{#filter.bet == null} = true or l.bet = :#{#filter.bet})
                AND (:#{#filter.recordable == null} = true or l.recordable = :#{#filter.recordable})
                AND (:#{#filter.nickname == null} = true or l.creatorNickname = :#{#filter.nickname} or l.acceptedNickname = :#{#filter.nickname})
        """,
    )
    fun filterInGivenOrder(
        pageable: Pageable,
        filter: LobbyFilterDto,
    ): Page<LobbyGame>

    /**
     * The waiting games a boost from [from] to [to] jumped over, of the
     * players who had paid for the place they lost (EG-372).
     *
     * Only bids: a game nobody boosted slips every time anybody posts one, and
     * its owner was never promised anything. The bounds are the booster's own
     * commission before and after, so this is exactly the set that was above
     * the booster and is now below it.
     *
     * Exclusive at both ends. A game whose bid equals [from] is left out
     * because `commission DESC, created_at DESC, id` — not the bid alone —
     * decided which of the two was above, and telling somebody they slipped
     * when they may not have is worse than saying nothing.
     */
    @Query(
        """
            SELECT l FROM LobbyGame l
            WHERE l.status = com.playchess2earn.chess.lobby.LobbyGameStatus.WAIT
              AND l.type = com.playchess2earn.chess.shared.chess.GameType.PUBLIC
              AND l.id <> :boostedId
              AND l.commission > :from
              AND l.commission < :to
        """,
    )
    fun findOutbidByBoost(
        @Param("boostedId") boostedId: String,
        @Param("from") from: BigDecimal,
        @Param("to") to: BigDecimal,
    ): List<LobbyGame>

    /** How many games of [type] are in [status] — `PUBLIC` + `WAIT` is what the lobby lists. */
    fun countByTypeAndStatus(
        type: GameType,
        status: LobbyGameStatus,
    ): Long

    fun existsByCreatorNicknameAndNicknameToChallengeAndStatus(
        creatorNickname: String,
        nicknameToChallenge: String,
        status: LobbyGameStatus,
    ): Boolean

    fun findByCreatorNicknameAndTypeAndStatus(
        creatorNickname: String,
        type: GameType,
        status: LobbyGameStatus,
    ): List<LobbyGame>

    /** The challenges [creatorNickname] sent that are still in [status], newest first (EG-800). */
    fun findByCreatorNicknameAndTypeAndStatusOrderByCreatedAtDesc(
        creatorNickname: String,
        type: GameType,
        status: LobbyGameStatus,
    ): List<LobbyGame>

    fun findByNicknameToChallengeAndTypeAndStatusOrderByCreatedAtDesc(
        nicknameToChallenge: String,
        type: GameType,
        status: LobbyGameStatus,
    ): List<LobbyGame>

    /**
     * Staked games these two accounts have set up together since [since], in
     * either seating.
     *
     * Native and symmetric: the pair is unordered, and the two player columns
     * are the only place the *accounts* are recorded — `games` carries only
     * denormalised nicknames, which a rename would slip.
     *
     * Counts lobby rows, so a rematch series counts once; see
     * `GameProperties.maxStakedRounds` for the other half of the ceiling.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT count(*) FROM lobby l
            WHERE l.bet > 0
              AND l.created_at >= :since
              AND (
                (l.white_player_id = :a AND l.black_player_id = :b)
                OR (l.white_player_id = :b AND l.black_player_id = :a)
              )
        """,
    )
    fun countStakedPairGamesSince(
        @Param("a") a: Long,
        @Param("b") b: Long,
        @Param("since") since: Date,
    ): Long

    /**
     * Whether [creatorId] has a board of their own in [status] whose Full flag
     * is [recordable] — a posted board or a challenge they sent (GR-PRES-18).
     */
    fun existsByCreatorIdAndRecordableAndStatus(
        creatorId: Long,
        recordable: Boolean,
        status: LobbyGameStatus,
    ): Boolean

    /**
     * The board's Full flag, read without a lock: it never changes after the
     * create. Null when there is no board.
     *
     * An accept asks it before the row lock, so that the Full-seat rule
     * (GR-PRES-18) is answered, and the joiner's claim taken, before the board
     * is locked: no path that holds a lobby row asks for a claim.
     */
    @Query("select l.recordable from LobbyGame l where l.id = :id")
    fun findRecordableById(@Param("id") id: String): Boolean?

    /**
     * Takes [userId]'s Full-seat claim (GR-PRES-18) for the rest of the
     * current transaction, waiting while another of their requests holds it.
     *
     * The two-key form, as `TournamentRepository.tryLockArena` uses, because
     * the single-key space belongs to the schema bootstrap.
     *
     * It blocks, where the arena lock does not, and it is keyed by the
     * caller's own id, so only one player's own Full requests ever queue on
     * it: a double click waits for the first click to commit, then sees what
     * it wrote. Two players whose ids hash alike share a claim, which costs
     * one of them a beat, never a double seat.
     *
     * `pg_advisory_xact_lock` returns `void`, which Hibernate cannot map,
     * hence the `count(*)` around it; the count is always 1 and means
     * nothing. It is an advisory lock and not a row lock, so it needs no
     * `*RowLock` fragment and no `GameAggregateWriteBoundaryTest` entry.
     */
    @IgnorableReturnValue
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(
        nativeQuery = true,
        value = "select count(*) from (select pg_advisory_xact_lock(hashtext('full-seat'), hashtext(cast(:userId as text)))) as claimed",
    )
    fun lockFullSeat(@Param("userId") userId: Long): Long

    /**
     * The open boards created before [before], oldest first — what the stale
     * sweep cancels (EG-721). Ids only, and a page of them: each is then
     * locked and re-read in a transaction of its own.
     */
    @Query(
        """
        select l.id from LobbyGame l
        where l.status = com.playchess2earn.chess.lobby.LobbyGameStatus.WAIT
          and l.createdAt < :before
        order by l.createdAt
        """,
    )
    fun findWaitingIdsCreatedBefore(
        @Param("before") before: Date,
        pageable: Pageable,
    ): List<String>
}
