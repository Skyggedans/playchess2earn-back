package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.util.Date

/** What kind of thing was found. Grows with the detectors. */
enum class CollusionFindingType {
    RESIGNED_FROM_WINNING,
    AGREED_DRAW_FROM_WINNING,
    WIN_TRADING_PAIR,
}

/** Where a finding stands with a human. */
enum class CollusionFindingStatus {
    /** Nobody has looked yet. */
    OPEN,

    /** An admin judged it harmless; the detector honours that as a cooldown. */
    DISMISSED,

    /** Turned into Tribunal cases. */
    CASES_OPENED,
}

/**
 * One thing the collusion detectors noticed.
 *
 * Every measurement is its own column rather than folded into a score, for the
 * same reason `fairplay_reports` is built that way: an admin ending somebody's
 * account has to be able to see *why*, and re-judging after a threshold change
 * needs the measurements, not the conclusions.
 *
 * [modelVersion] is the comparability key — a finding made under one set of
 * thresholds is not the same claim as one made under another.
 */
@Entity
@Table(
    name = "collusion_findings",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_collusion_findings_round",
            columnNames = ["type", "game_id", "round_number", "side", "model_version"],
        ),
    ],
    indexes = [
        Index(name = "idx_collusion_findings_status", columnList = "status, created_at"),
        Index(name = "idx_collusion_findings_nickname", columnList = "nickname, created_at"),
    ],
)
class CollusionFinding(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val type: CollusionFindingType,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    var status: CollusionFindingStatus = CollusionFindingStatus.OPEN,
    @Column(name = "game_id")
    val gameId: String? = null,
    @Column(name = "round_number")
    val roundNumber: Int? = null,
    /** The side that gave the game up. */
    @Column
    @Enumerated(EnumType.STRING)
    val side: GameSide? = null,
    /** Denormalised so a finding reads without a join; the account link is [userId]. */
    @Column
    var nickname: String? = null,
    @Column(name = "user_id")
    var userId: Long? = null,
    @Column(name = "opponent_nickname")
    var opponentNickname: String? = null,
    @Column
    var staked: Boolean = false,
    @Column
    var stake: java.math.BigDecimal? = null,
    /** The conceding player's own advantage, in centipawns, at the moment they gave up. */
    @Column(name = "conceder_cp")
    var concederCp: Int? = null,
    @Column(name = "conceder_mate")
    var concederMate: Int? = null,
    @Column(name = "half_moves")
    var halfMoves: Int? = null,
    /** Who chose to end it — the resigner, or the player whose draw offer was taken. */
    @Column(name = "concluded_by")
    var concludedBy: String? = null,
    // --- pair findings: the two accounts, and everything measured about them ---
    @Column(name = "user_a_id")
    val userAId: Long? = null,
    @Column(name = "user_b_id")
    val userBId: Long? = null,
    /** Boards, not games — a rematch series is one lobby row and many rounds. */
    @Column
    var boards: Int? = null,
    @Column(name = "distinct_games")
    var distinctGames: Int? = null,
    /** Taken from the weaker side: the claim is bounded by whoever concentrates less. */
    @Column
    var concentration: Double? = null,
    @Column(name = "challenge_share")
    var challengeShare: Double? = null,
    /** How lopsided the result is against a coin flip, in standard deviations. */
    @Column(name = "result_z")
    var resultZ: Double? = null,
    @Column(name = "draw_share")
    var drawShare: Double? = null,
    /**
     * The heaviest term and the hard gate: how much worse the presumed dumper
     * played here than they play elsewhere. Without it this is a detector of
     * friendship rather than of an offence.
     */
    @Column(name = "throw_z")
    var throwZ: Double? = null,
    @Column(name = "acpl_in_pair")
    var acplInPair: Int? = null,
    @Column(name = "acpl_baseline")
    var acplBaseline: Int? = null,
    @Column(name = "baseline_rounds")
    var baselineRounds: Int? = null,
    /** Null, not zero, while `money.enforce` is off — the ledger has no game rows then. */
    @Column(name = "net_flow_usd")
    var netFlowUsd: java.math.BigDecimal? = null,
    @Column(name = "net_flow_ratio")
    var netFlowRatio: Double? = null,
    /** Combined account-link weight for the pair, if the graph found one. */
    @Column(name = "link_weight")
    var linkWeight: Double? = null,
    @Column
    var risk: Double? = null,
    /** Why it did not qualify, when it did not. */
    @Column
    var reason: String? = null,
    @Column(name = "model_version", nullable = false)
    var modelVersion: Int = 0,
    /** Set when an admin has looked; the detector then leaves the finding alone. */
    @Column(name = "reviewed_by")
    var reviewedBy: Long? = null,
    @Column(name = "reviewed_at")
    var reviewedAt: Date? = null,
    /** An admin's free text, like [CollusionAddress.note] (EG-500). */
    @Column(name = "review_note", columnDefinition = "text")
    var reviewNote: String? = null,
) : AbstractEntity()

interface CollusionFindingRepository : JpaRepository<CollusionFinding, Long> {
    fun findByTypeAndGameIdAndRoundNumberAndSideAndModelVersion(
        type: CollusionFindingType,
        gameId: String,
        roundNumber: Int,
        side: GameSide,
        modelVersion: Int,
    ): CollusionFinding?

    fun findByTypeAndUserAIdAndUserBIdAndModelVersion(
        type: CollusionFindingType,
        userAId: Long,
        userBId: Long,
        modelVersion: Int,
    ): CollusionFinding?

    fun findAllByStatusOrderByCreatedAtDesc(status: CollusionFindingStatus): List<CollusionFinding>

    fun countByStatus(status: CollusionFindingStatus): Long

    /** Whether an account is named by any open finding — the payout-hold question. */
    fun existsByStatusAndUserAId(
        status: CollusionFindingStatus,
        userAId: Long,
    ): Boolean

    fun existsByStatusAndUserBId(
        status: CollusionFindingStatus,
        userBId: Long,
    ): Boolean

    fun existsByStatusAndUserId(
        status: CollusionFindingStatus,
        userId: Long,
    ): Boolean
}
