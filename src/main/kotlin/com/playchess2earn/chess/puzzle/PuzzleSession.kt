package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.math.BigDecimal
import java.security.SecureRandom
import java.time.Instant
import java.util.Date

/**
 * One run of puzzles by one or more players under a single set of money terms.
 *
 * Everything that decides an outcome lives here rather than on the client: the
 * clock ([startedAt]/[deadlineAt]), the terms ([stake], [rakeBps], [targetSolves],
 * [multiplierBps]) and the settlement marker ([settledAt], which together with
 * `MoneyService`'s own "no escrow left" guard makes settlement idempotent).
 *
 * [pot] is the gross prize before rake, recorded at start so a later change to
 * configuration cannot retroactively alter what a running session pays.
 */
@Entity
@Table(name = "puzzle_sessions")
class PuzzleSession(
    @Id
    @Column(length = 16)
    val id: String = PuzzleIdGenerator.generateId(),
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val mode: PuzzleMode,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: PuzzleSessionStatus,
    @Column(nullable = false, precision = 19, scale = 2)
    val stake: BigDecimal = BigDecimal.ZERO,
    /** House cut of the pot in basis points; 800 = 8%. */
    @Column(name = "rake_bps", nullable = false)
    val rakeBps: Int = 0,
    @Column(nullable = false, precision = 19, scale = 2)
    val pot: BigDecimal = BigDecimal.ZERO,
    @Column(nullable = false)
    val seats: Int = 1,
    @Column(name = "duration_secs")
    val durationSecs: Int? = null,
    @Column(name = "target_solves")
    val targetSolves: Int? = null,
    /** Rush payout multiplier in basis points; 24000 = 2.4x. */
    @Column(name = "multiplier_bps")
    val multiplierBps: Int? = null,
    @Column(name = "rating_band_min")
    val ratingBandMin: Int? = null,
    @Column(name = "rating_band_max")
    val ratingBandMax: Int? = null,
    @Column(name = "started_at")
    val startedAt: Instant? = null,
    @Column(name = "deadline_at")
    val deadlineAt: Instant? = null,
    @Column(name = "finished_at")
    val finishedAt: Instant? = null,
    @Column(name = "settled_at")
    val settledAt: Instant? = null,
) : AbstractEntity()

fun PuzzleSession.copy(
    status: PuzzleSessionStatus = this.status,
    pot: BigDecimal = this.pot,
    startedAt: Instant? = this.startedAt,
    deadlineAt: Instant? = this.deadlineAt,
    finishedAt: Instant? = this.finishedAt,
    settledAt: Instant? = this.settledAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): PuzzleSession =
    PuzzleSession(
        id = this.id,
        mode = this.mode,
        status = status,
        stake = this.stake,
        rakeBps = this.rakeBps,
        pot = pot,
        seats = this.seats,
        durationSecs = this.durationSecs,
        targetSolves = this.targetSolves,
        multiplierBps = this.multiplierBps,
        ratingBandMin = this.ratingBandMin,
        ratingBandMax = this.ratingBandMax,
        startedAt = startedAt,
        deadlineAt = deadlineAt,
        finishedAt = finishedAt,
        settledAt = settledAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }

/**
 * Session ids are short, URL-safe and unguessable. Deliberately a copy of the
 * lobby's generator rather than an import: reaching into `lobby` for eight
 * characters would add a module dependency that means nothing.
 */
object PuzzleIdGenerator {
    private const val ALLOWED_CHARACTERS =
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    fun generateId(length: Int = 12): String {
        val rng = SecureRandom()

        return (0 until length)
            .map { ALLOWED_CHARACTERS[rng.nextInt(ALLOWED_CHARACTERS.length)] }
            .joinToString("")
    }
}
