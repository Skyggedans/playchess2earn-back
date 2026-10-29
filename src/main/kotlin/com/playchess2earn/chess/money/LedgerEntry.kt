package com.playchess2earn.chess.money

import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * One person's money under one reference: the exact slice of the ledger a
 * statement asks for.
 *
 * All three parts, never fewer. Reserve and release types are shared by every
 * holder of a reference — a tournament's escrow holds the organizer's fund,
 * each entrant's fee and a brand's boost under the same id — so a reference
 * alone would read somebody else's money as the asker's. The user is what
 * keeps a brand's statement to the balance it actually held.
 */
data class LedgerLeg(
    val referenceType: String,
    val referenceId: String,
    val userId: Long,
)

/**
 * A ledger row as a statement shows it: when, whose, what kind, how much and
 * against what.
 *
 * [amount] is the row's own signed change to available (− out, + back), so a
 * list of these sums to what the holder's balance moved. [nickname] rides
 * along because a statement names the person whose money moved; reading it
 * here saves the caller a lookup per row.
 */
data class LedgerEntry(
    val id: Long,
    val at: Instant,
    val userId: Long,
    val nickname: String,
    val type: BalanceTxType,
    val amount: BigDecimal,
    val referenceType: String,
    val referenceId: String,
)

/**
 * Where a page of the ledger resumes: the (time, id) of the last row the
 * caller has already seen.
 *
 * A pair and not a timestamp, because two movements can share an instant to
 * the microsecond — a settlement writes several in one statement — and a
 * cursor that only knew the time would either repeat them or step over them.
 * The id breaks the tie in the same order the query sorts by.
 */
data class LedgerCursor(
    val at: Instant,
    val id: Long,
) {
    /**
     * The cursor as one opaque token for a client to hand back.
     *
     * Microseconds, because that is what the column holds and the comparison
     * has to be exact: a cursor rounded to the millisecond sits *before* the
     * row it names, so the row — and every other one inside that millisecond
     * — is served again or stepped over. A statement row's own `at` is
     * milliseconds, for display, which is exactly why the cursor is issued by
     * the server and not rebuilt by the caller from a row (EG-633).
     */
    fun encode(): String = "${ChronoUnit.MICROS.between(Instant.EPOCH, at)}:$id"

    companion object {
        /** Reads back [encode], or null when [token] is not one. */
        fun decode(token: String): LedgerCursor? {
            val micros = token.substringBefore(':', "").toLongOrNull() ?: return null
            val id = token.substringAfter(':', "").toLongOrNull() ?: return null

            return LedgerCursor(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), id)
        }
    }
}

/**
 * One keyset page: [entries] newest first, and whether older rows remain.
 *
 * There is no page number, on purpose. An offset counted from the top of a
 * ledger that is still being written serves a row twice when one arrives
 * above the window and hides one when a row leaves it; the cursor is anchored
 * to a row instead, so what the reader has already seen cannot move (EG-633).
 */
data class LedgerPage(
    val entries: List<LedgerEntry>,
    val hasMore: Boolean,
)
