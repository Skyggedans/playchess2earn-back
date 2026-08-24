package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.util.Date

/** What became of a moderator's good-faith bond. */
enum class ModeratorBondState {
    /** Escrowed, and the account may moderate. */
    HELD,

    /** Given back in full on retirement, accuracy having held up. */
    RETURNED,

    /** Kept on retirement below the published accuracy floor. */
    SLASHED,
}

/**
 * The refundable stake a moderator posts before reviewing.
 *
 * One row per account, ever — the unique constraint is the only level at which
 * two concurrent posts cannot both succeed. The money itself is not here: it is
 * escrowed on the user's balance under `MoneyService.REF_MODERATOR_BOND`, the
 * same custody path every other hold in the system uses. [amountUsd] records
 * what was asked for at the time, so a later change to the configured figure
 * never rewrites what somebody actually posted.
 */
@Entity
@Table(
    name = "tribunal_moderator_bonds",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_moderator_bonds_user", columnNames = ["user_id"]),
    ],
)
class ModeratorBond(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "amount_usd", nullable = false)
    val amountUsd: BigDecimal,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val state: ModeratorBondState = ModeratorBondState.HELD,
    @Column(name = "posted_at", nullable = false)
    val postedAt: Date,
    @Column(name = "settled_at")
    val settledAt: Date? = null,
    /** The accuracy the settlement was decided on; null when never judged. */
    @Column(name = "settled_accuracy_pct")
    val settledAccuracyPct: Int? = null,
) : AbstractEntity()

/** Mutable columns only — see [CalibrationSession.copy]. */
fun ModeratorBond.copy(
    state: ModeratorBondState = this.state,
    settledAt: Date? = this.settledAt,
    settledAccuracyPct: Int? = this.settledAccuracyPct,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): ModeratorBond =
    ModeratorBond(
        id = this.id,
        userId = this.userId,
        amountUsd = this.amountUsd,
        state = state,
        postedAt = this.postedAt,
        settledAt = settledAt,
        settledAccuracyPct = settledAccuracyPct,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
