package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.analysis.RoundRef
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.io.Serializable
import java.math.BigDecimal
import java.util.Date

/** One report per player per round. */
data class FairPlayReportId(
    val gameId: String = "",
    val roundNumber: Int = 0,
    val side: GameSide = GameSide.WHITE,
) : Serializable

/**
 * What one player's play in one round looked like to the detector.
 *
 * Every input is stored as its own column rather than as a score alone, because
 * a moderator deciding somebody's account has to be able to see *why*, and a
 * single opaque number is not evidence. The columns are also what makes a
 * threshold change auditable after the fact: re-scoring old games needs the
 * measurements, not the conclusions.
 *
 * [engine], [engineVersion], [moveTimeMs] and [modelVersion] together are the
 * comparability key. Reports produced by different engine builds, different
 * think times or a different model are not averaged with each other — an engine
 * upgrade shifts every match rate at once, and silently mixing the two sides of
 * one would look exactly like a player who suddenly improved.
 */
@Entity
@Table(
    name = "fairplay_reports",
    indexes = [
        Index(name = "idx_fairplay_reports_nickname", columnList = "nickname, created_at"),
        Index(name = "idx_fairplay_reports_window", columnList = "nickname, staked, created_at"),
        Index(name = "idx_fairplay_reports_created_at", columnList = "created_at"),
    ],
)
@IdClass(FairPlayReportId::class)
class FairPlayReport(
    @Id
    @Column(name = "game_id")
    val gameId: String,
    @Id
    @Column(name = "round_number")
    val roundNumber: Int,
    @Id
    @Enumerated(EnumType.STRING)
    val side: GameSide,
    @Column(nullable = false)
    var nickname: String,
    @Column(name = "user_id")
    var userId: Long? = null,
    @Column
    @Enumerated(EnumType.STRING)
    var variant: GameVariant,
    @Column
    @Enumerated(EnumType.STRING)
    var speed: Speed,
    @Column(nullable = false)
    var staked: Boolean = false,
    @Column
    var stake: BigDecimal? = null,
    @Column(nullable = false)
    var recorded: Boolean = false,
    // --- comparability key ---
    @Column
    var engine: String? = null,
    @Column(name = "engine_version")
    var engineVersion: String? = null,
    @Column(name = "move_time_ms")
    var moveTimeMs: Int? = null,
    @Column(name = "model_version", nullable = false)
    var modelVersion: Int = 0,
    // --- sample sizes: how much this report is actually based on ---
    @Column(name = "total_plies", nullable = false)
    var totalPlies: Int = 0,
    @Column(name = "scored_plies", nullable = false)
    var scoredPlies: Int = 0,
    @Column(name = "critical_plies", nullable = false)
    var criticalPlies: Int = 0,
    // --- raw measurements, one column each so the breakdown is readable ---
    @Column(name = "think_time_rho")
    var thinkTimeRho: Double? = null,
    @Column(name = "think_time_log_cv")
    var thinkTimeLogCv: Double? = null,
    @Column(name = "inversion_rate")
    var inversionRate: Double? = null,
    @Column(name = "critical_match_rate")
    var criticalMatchRate: Double? = null,
    @Column(name = "overall_match_rate")
    var overallMatchRate: Double? = null,
    @Column(name = "expected_match_rate")
    var expectedMatchRate: Double? = null,
    @Column(name = "match_z")
    var matchZ: Double? = null,
    @Column
    var acpl: Int? = null,
    /** The engine's own accuracy figure — shown to moderators, never scored on. */
    @Column(name = "engine_accuracy")
    var engineAccuracy: Double? = null,
    @Column(name = "phase_acpl_cv")
    var phaseAcplCv: Double? = null,
    @Column(name = "clock_degradation")
    var clockDegradation: Double? = null,
    @Column(name = "baseline_games", nullable = false)
    var baselineGames: Int = 0,
    @Column(name = "self_z")
    var selfZ: Double? = null,
    @Column(name = "rating_z")
    var ratingZ: Double? = null,
    @Column
    var rating: Int? = null,
    @Column(name = "opponent_rating")
    var opponentRating: Int? = null,
    // --- sub-scores; null means the signal could not be computed, not zero ---
    @Column(name = "s_timing")
    var sTiming: Double? = null,
    @Column(name = "s_match")
    var sMatch: Double? = null,
    @Column(name = "s_consistency")
    var sConsistency: Double? = null,
    @Column(name = "s_baseline")
    var sBaseline: Double? = null,
    @Column(name = "context_weight", nullable = false)
    var contextWeight: Double = 1.0,
    @Column
    var risk: Double? = null,
    /** True when the round could not support a score; [risk] is then null. */
    @Column(nullable = false)
    var insufficient: Boolean = true,
    @Column
    var reason: String? = null,
    /** Per-ply detail for the moderator chart, capped. */
    @Column(name = "details_json", columnDefinition = "TEXT")
    var detailsJson: String? = null,
    /**
     * What was scored: a chess round, or a paid puzzle session (EG-818). The
     * game detector's windows and counts read GAME rows only.
     */
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    var source: FairPlayReportSource = FairPlayReportSource.GAME,
    /** A puzzle report holds the player's payouts until then, unless cleared first. */
    @Column(name = "held_until")
    var heldUntil: Date? = null,
    /** When a person cleared the hold — a payout review approved, say. */
    @Column(name = "cleared_at")
    var clearedAt: Date? = null,
) : AbstractEntity()

/** What a fairplay report scored. */
enum class FairPlayReportSource {
    GAME,

    /** A paid puzzle session; `game_id` is `puzzle:<session id>`, `round_number` the seat. */
    PUZZLE,
}

interface FairPlayReportRepository : JpaRepository<FairPlayReport, FairPlayReportId> {
    fun findByGameIdAndRoundNumber(
        gameId: String,
        roundNumber: Int,
    ): List<FairPlayReport>

    /**
     * Everyone with a fresh scored staked game — the auto-detector's candidates.
     *
     * Plain JPQL over our own table: the two cross-module native queries the
     * tribunal used to reach into `game_analyses`/`games`/`lobby` exist only
     * because there was nowhere else to ask. Now there is.
     */
    @Query(
        """
        select distinct r.nickname from FairPlayReport r
        where r.createdAt >= :since and r.staked = true and r.risk is not null
          and r.source = com.playchess2earn.chess.fairplay.FairPlayReportSource.GAME
        """,
    )
    fun findRecentlyScoredNicknames(
        @Param("since") since: Date,
    ): List<String>

    /**
     * Distinct rounds the detector actually scored since [since].
     *
     * `risk is not null` is what "scored" means here, matching
     * [findRecentlyScoredNicknames]: a round the detector looked at and declined
     * to score is not a verified game. Distinct on the round, because a report
     * is written per player per round — and a round, not the game id, because a
     * rematch is a new round under the same id and a board checked in its own
     * right (EG-490).
     *
     * Unlike its neighbour this counts casual play too — the claim on the
     * anti-cheat card is about how many boards were checked, not how much money
     * was on them.
     */
    @Query(
        nativeQuery = true,
        value = """
        select count(*) from (
            select distinct r.game_id, r.round_number from fairplay_reports r
            where r.created_at >= :since and r.risk is not null and r.source = 'GAME'
        ) scored
        """,
    )
    fun countVerifiedGamesSince(
        @Param("since") since: Date,
    ): Long

    /** The player's staked game reports, newest first; a puzzle report is never one of them. */
    @Query(
        """
        select r from FairPlayReport r
        where r.nickname = :nickname and r.staked = true
          and r.source = com.playchess2earn.chess.fairplay.FairPlayReportSource.GAME
        order by r.createdAt desc
        limit 24
        """,
    )
    fun findTop24ByNicknameAndStakedTrueOrderByCreatedAtDesc(
        @Param("nickname") nickname: String,
    ): List<FairPlayReport>

    /** The player's own control group: same ladder, most recent first. */
    @Query(
        """
        select r from FairPlayReport r
        where r.nickname = :nickname and r.variant = :variant and r.speed = :speed and r.staked = true
          and r.source = com.playchess2earn.chess.fairplay.FairPlayReportSource.GAME
        order by r.createdAt desc
        limit 24
        """,
    )
    fun findTop24ByNicknameAndVariantAndSpeedAndStakedTrueOrderByCreatedAtDesc(
        @Param("nickname") nickname: String,
        @Param("variant") variant: GameVariant,
        @Param("speed") speed: Speed,
    ): List<FairPlayReport>

    fun findByGameId(gameId: String): List<FairPlayReport>

    /** A player's paid puzzle reports (EG-818), newest first. */
    fun findTop24ByNicknameAndSourceOrderByCreatedAtDesc(
        nickname: String,
        source: FairPlayReportSource,
    ): List<FairPlayReport>

    /** Whether a puzzle report still holds [userId]'s payouts at [now]. */
    @Query(
        """
        select count(r) > 0 from FairPlayReport r
        where r.userId = :userId
          and r.source = com.playchess2earn.chess.fairplay.FairPlayReportSource.PUZZLE
          and r.clearedAt is null
          and r.heldUntil > :now
        """,
    )
    fun existsPuzzleHold(
        @Param("userId") userId: Long,
        @Param("now") now: Date,
    ): Boolean

    /**
     * Analysed rounds inside the window that carry no report at the current model
     * version, newest first.
     *
     * Serves the missed-event case and the re-score after a model bump with one
     * query — an old report and no report are the same thing to a detector that
     * refuses to compare across versions.
     *
     * Native because it spans `game_analyses` and `lobby`. [minBet] carries the
     * staked-only switch as data: 0 requires a stake, a negative value takes
     * everything.
     */
    @Query(
        nativeQuery = true,
        value = """
            select ga.game_id as gameId, ga.round_number as roundNumber
            from game_analyses ga
            join lobby l on l.id = ga.game_id
            left join fairplay_reports fr
                on fr.game_id = ga.game_id
                and fr.round_number = ga.round_number
                and fr.model_version = :modelVersion
            where ga.status = 'READY'
              and coalesce(ga.updated_at, ga.created_at) >= :since
              and l.bet > :minBet
              and l.variant in (:variants)
              and fr.game_id is null
            order by coalesce(ga.updated_at, ga.created_at) desc
            limit :limit
        """,
    )
    fun findRoundsNeedingScoring(
        @Param("variants") variants: Collection<String>,
        @Param("since") since: Date,
        @Param("minBet") minBet: BigDecimal,
        @Param("modelVersion") modelVersion: Int,
        @Param("limit") limit: Int,
    ): List<RoundRef>
}
