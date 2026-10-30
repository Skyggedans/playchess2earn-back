package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.util.Date

/**
 * What one guilty Tribunal verdict paid back to the player on the other side of
 * the board.
 *
 * **In `money` rather than `tribunal`, and that placement is forced.** `tribunal`
 * writes these; `game` reads them, to put the fair-play card in a player's game
 * history. `game -> tribunal` would be a module cycle. `game -> money` and
 * `tribunal -> money` are both already legal, and this genuinely is a ledger
 * artifact: it is the receipt for the two [BalanceTransaction] rows the verdict
 * produced.
 *
 * The amounts are broken out rather than reduced to one figure because they mean
 * different things and the copy names them separately: [stakeAmount] is what the
 * victim lost, [feeAmount] is the rake the platform took on a game it should
 * never have settled, [clawedBackAmount] is what could still be recovered from
 * the cheat, and [platformCoveredAmount] is the rest — which the platform eats,
 * so that the victim is made whole whatever the offender's balance looks like by
 * the time a panel decides.
 *
 * [caseId] and [offenderUserId] are plain scalars with no FK, the same doctrine as
 * `reputation_events.case_id`: they point across a module boundary this table
 * must not create an entity edge over.
 */
@Entity
@Table(
    name = "fairplay_refunds",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_fairplay_refunds_case", columnNames = ["case_id"]),
    ],
    indexes = [
        Index(name = "idx_fairplay_refunds_victim", columnList = "victim_user_id"),
        Index(name = "idx_fairplay_refunds_game", columnList = "game_id"),
    ],
)
class FairPlayRefund(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    /**
     * The Tribunal case that produced this. UNIQUE — that constraint, not a check
     * in the service, is what makes a verdict impossible to pay out twice.
     */
    @Column(name = "case_id", nullable = false)
    val caseId: Long,
    @Column(name = "game_id", nullable = false)
    val gameId: String,
    @Column(name = "round_number")
    val roundNumber: Int? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "victim_user_id", referencedColumnName = "id", nullable = false)
    val victim: User,
    @Column(name = "offender_user_id", nullable = false)
    val offenderUserId: Long,
    /** What the victim staked and lost. */
    @Column(name = "stake_amount", nullable = false)
    val stakeAmount: BigDecimal,
    /** The platform's rake on that game, returned with the stake. */
    @Column(name = "fee_amount", nullable = false)
    val feeAmount: BigDecimal,
    /** Paid to the victim: [stakeAmount] + [feeAmount], always in full. */
    @Column(name = "refunded_amount", nullable = false)
    val refundedAmount: BigDecimal,
    /** Recovered from the offender's available balance — often less than the whole. */
    @Column(name = "clawed_back_amount", nullable = false)
    val clawedBackAmount: BigDecimal,
    /** [refundedAmount] − [clawedBackAmount]. The platform's share of its own mistake. */
    @Column(name = "platform_covered_amount", nullable = false)
    val platformCoveredAmount: BigDecimal,
    /**
     * Rating points credited back, or null when there was nothing to work from
     * (a casual game, or no history row for it).
     *
     * A credit, never a recomputation — see `RatingService.adjust`.
     */
    @Column(name = "rating_restored")
    val ratingRestored: Int? = null,
    @Column(name = "paid_at", nullable = false)
    val paidAt: Date,
    /**
     * When [clawedBackAmount] went back to the offender, because an appeal
     * overturned the verdict (EG-571). Null while the verdict stands, and for
     * good when nothing was clawed back. The refund itself is never taken back.
     */
    @Column(name = "clawback_returned_at")
    val clawbackReturnedAt: Date? = null,
    /**
     * What the verdict's fine took off the convicted account for the panel that
     * convicted them (EG-667) — zero when there was nothing left to take, and
     * for every verdict decided before the pool existed.
     *
     * Here rather than summed off the ledger for the same reason
     * [clawedBackAmount] is: the overturn has to give back exactly what was
     * taken, and reading that off a conditional update of this row is what
     * makes giving it back twice impossible.
     */
    @Column(name = "fine_collected_amount", nullable = false)
    val fineCollectedAmount: BigDecimal = BigDecimal.ZERO,
    /**
     * When [fineCollectedAmount] went back to the accused, an appeal having
     * overturned the verdict. Null while it stands, and for good when the fine
     * took nothing. The panel's fees are never taken back.
     */
    @Column(name = "fine_returned_at")
    val fineReturnedAt: Date? = null,
) : AbstractEntity()
