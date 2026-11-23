package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.LockModeType
import jakarta.persistence.Table
import org.springframework.data.domain.Limit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.io.Serializable
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Where a round's engine pass stands.
 *
 * PENDING waits for a replica, RUNNING is one replica's claim on it (EG-529):
 * only the run holding the claim may move the row on, to READY or FAILED.
 */
enum class GameAnalysisStatus { PENDING, RUNNING, READY, FAILED }

/**
 * One run's hold on a round: the replica that took it and when (EG-529).
 *
 * [at] is truncated to the microsecond Postgres keeps, so the claim read back
 * from the row compares equal to the one the run remembers.
 */
data class AnalysisClaim(
    val by: String,
    val at: Instant,
)

/**
 * What asked for a round to be analysed.
 *
 * Informational rather than a state machine, and expected to gain members (a
 * moderator-triggered re-analysis, say), so the column deliberately carries no
 * CHECK constraint — `ddl-auto: update` never widens one, and `notifications
 * .type` already cost six migrations for exactly that.
 */
enum class GameAnalysisSource { ON_DEMAND, AUTOMATIC }

/** Composite key — one analysis per (game, round). */
data class GameAnalysisId(
    val gameId: String = "",
    val roundNumber: Int = 0,
) : Serializable

/**
 * The cached post-game analysis for one round. One row per (game, round); the
 * per-move detail is kept as a JSON blob since it's only ever read whole, while
 * the per-player summary lives in columns for cheap querying later.
 */
@Entity
@Table(name = "game_analyses")
@IdClass(GameAnalysisId::class)
class GameAnalysis(
    @Id
    @Column(name = "game_id")
    val gameId: String,
    @Id
    @Column(name = "round_number")
    val roundNumber: Int,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    var status: GameAnalysisStatus,
    @Column
    var engine: String? = null,
    /**
     * The exact engine build the numbers came from.
     *
     * Recorded because an engine upgrade shifts every match rate and accuracy;
     * anything comparing a player's games across time has to refuse to mix
     * builds, and cannot do that unless the build is on the row.
     */
    @Column(name = "engine_version")
    var engineVersion: String? = null,
    @Column
    var depth: Int? = null,
    @Column(name = "move_time_ms")
    var moveTimeMs: Int? = null,
    /**
     * How many times the engine pass has been attempted for this round.
     *
     * Bounds retries: the sweep re-queues FAILED rounds, and without a counter a
     * permanently unanalysable game would be retried forever.
     */
    @Column(nullable = false)
    var attempts: Int = 0,
    /** What asked for this analysis — a viewer, or the automatic post-game pass. */
    @Column
    @Enumerated(EnumType.STRING)
    var source: GameAnalysisSource? = null,
    @Column(name = "moves_json", columnDefinition = "TEXT")
    var movesJson: String? = null,
    @Column(name = "white_accuracy")
    var whiteAccuracy: Double? = null,
    @Column(name = "white_acpl")
    var whiteAcpl: Int? = null,
    @Column(name = "white_inaccuracies")
    var whiteInaccuracies: Int? = null,
    @Column(name = "white_mistakes")
    var whiteMistakes: Int? = null,
    @Column(name = "white_blunders")
    var whiteBlunders: Int? = null,
    @Column(name = "black_accuracy")
    var blackAccuracy: Double? = null,
    @Column(name = "black_acpl")
    var blackAcpl: Int? = null,
    @Column(name = "black_inaccuracies")
    var blackInaccuracies: Int? = null,
    @Column(name = "black_mistakes")
    var blackMistakes: Int? = null,
    @Column(name = "black_blunders")
    var blackBlunders: Int? = null,
    /**
     * The round's one recap before EG-803, now kept per language in
     * `game_narratives` (V160 moved these over). No longer read or written;
     * the column stays.
     */
    @Column(name = "narrative_text", columnDefinition = "TEXT")
    var narrativeText: String? = null,
    /** The language of [narrativeText]; no longer read or written either. */
    @Column(name = "narrative_lang")
    var narrativeLang: String? = null,
    /**
     * When the latest engine pass was claimed (EG-529). Kept after the pass
     * ends, with [claimedBy], as the record of who ran it.
     */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,
    /** The replica ([com.playchess2earn.chess.shared.replica.Replica.id]) that claimed it. */
    @Column(name = "claimed_by", length = 64)
    var claimedBy: String? = null,
) : AbstractEntity() {
    /** Whether [claim]'s run still owns this round, and so may finish it. */
    fun isHeldBy(claim: AnalysisClaim): Boolean = status == GameAnalysisStatus.RUNNING && claimedBy == claim.by && claimedAt == claim.at
}

/** One (game, round) the sweep wants analysed. */
interface RoundRef {
    fun getGameId(): String

    fun getRoundNumber(): Int
}

interface GameAnalysisRepository : JpaRepository<GameAnalysis, GameAnalysisId> {
    /**
     * Takes a PENDING round for one engine pass; 1 if this call took it, 0 if
     * it was not PENDING (another replica has it, or it is done).
     *
     * One conditional UPDATE, so two replicas reaching the same row cannot both
     * win: the second waits on the first's row lock and then finds the row no
     * longer PENDING.
     */
    @Transactional
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            update game_analyses
            set status = 'RUNNING', claimed_at = :at, claimed_by = :by
            where game_id = :gameId and round_number = :roundNumber and status = 'PENDING'
        """,
    )
    fun claim(
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
        @Param("by") by: String,
        @Param("at") at: Instant,
    ): Int

    /**
     * Hands back every RUNNING round claimed before [claimedBefore]: its run
     * outlived the engine call's own timeout, so its replica stopped or hung.
     * The old claim stays on the row until the next one overwrites it; a late
     * result from it no longer matches the row and is dropped.
     */
    @Transactional
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            update game_analyses
            set status = 'PENDING'
            where status = 'RUNNING' and claimed_at < :claimedBefore
        """,
    )
    fun releaseStaleClaims(
        @Param("claimedBefore") claimedBefore: Instant,
    ): Int

    /**
     * PENDING rounds, longest-waiting first. [everySource] false leaves out all
     * but the ON_DEMAND ones, which a player asked for.
     */
    @Query(
        """
            select a.gameId as gameId, a.roundNumber as roundNumber
            from GameAnalysis a
            where a.status = com.playchess2earn.chess.analysis.GameAnalysisStatus.PENDING
              and (:everySource = true or a.source = com.playchess2earn.chess.analysis.GameAnalysisSource.ON_DEMAND)
            order by coalesce(a.updatedAt, a.createdAt)
        """,
    )
    fun findRecoverable(
        @Param("everySource") everySource: Boolean,
        limit: Limit,
    ): List<RoundRef>

    /** The row, locked until the caller's transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from GameAnalysis a where a.gameId = :gameId and a.roundNumber = :roundNumber")
    fun lockById(
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
    ): GameAnalysis?

    /**
     * Concluded rounds inside the window that still have no usable analysis,
     * newest first.
     *
     * Covers two jobs with one query: rounds whose conclusion event was lost,
     * and the historical backfill of games played while the engine was
     * switched off. A round the executor rejected under load is PENDING, not
     * missing; the recovery pass ([findRecoverable]) picks that one up.
     *
     * Native because it spans `game_rounds` and `lobby`. [minBet] carries the
     * staked-only switch as data — pass 0 to require a stake, a negative value to
     * take every game — which keeps the predicate a plain comparison instead of a
     * boolean parameter Postgres would have to infer a type for.
     */
    @Query(
        nativeQuery = true,
        value = """
            select gr.game_id as gameId, gr.number as roundNumber
            from game_rounds gr
            join lobby l on l.id = gr.game_id
            left join game_analyses ga
                on ga.game_id = gr.game_id and ga.round_number = gr.number
            where gr.status in (:statuses)
              and gr.ended_at >= :since
              and gr.half_moves >= :minPlies
              and l.bet > :minBet
              and l.variant in (:variants)
              and (
                ga.game_id is null
                or (
                    ga.status = 'FAILED'
                    and coalesce(ga.attempts, 0) < :maxAttempts
                    and coalesce(ga.updated_at, ga.created_at) < :retryBefore
                )
              )
            order by gr.ended_at desc
            limit :limit
        """,
    )
    fun findRoundsNeedingAnalysis(
        @Param("statuses") statuses: Collection<String>,
        @Param("variants") variants: Collection<String>,
        @Param("since") since: Instant,
        @Param("retryBefore") retryBefore: Date,
        @Param("minBet") minBet: BigDecimal,
        @Param("minPlies") minPlies: Int,
        @Param("maxAttempts") maxAttempts: Int,
        @Param("limit") limit: Int,
    ): List<RoundRef>
}
