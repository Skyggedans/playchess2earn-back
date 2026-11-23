package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.sql.Timestamp

/**
 * The game's balance façade — `game` and `lobby` call it to check funds, reserve
 * bets, refund, take cancel penalties and settle a finished game. It is backed by
 * the [UserBalance] / [BalanceTransaction] ledger.
 *
 * Every method is a no-op / permissive unless [MoneyProperties.enforce] is on, so
 * this can ship before deposits exist without breaking paid games (see
 * [MoneyProperties]). Balance mutations run inside the caller's `@Transactional`
 * boundary and contend the `@Version` row, so a concurrent conflict rolls the
 * caller's transaction back (retry is a follow-up once enforcement is enabled).
 *
 * Money model: [UserBalance.availableAmount] is spendable, [UserBalance.pendingAmount]
 * is escrowed (an open bet reserve). A reserve moves available → pending; on
 * settlement every escrow is first released back to available, then the wager is
 * charged, so every ledger row carries a real signed delta to available (no
 * zero-amount rows). Reserves are additive per lobby id and span both players, so
 * releases key on the lobby id across users.
 */
@Service
class MoneyService(
    private val userBalanceRepository: UserBalanceRepository,
    private val balanceTransactionRepository: BalanceTransactionRepository,
    private val moneyProperties: MoneyProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Total USD held across all balances (available + pending) — the ledger side of reconciliation. */
    fun totalCustodyUsd(): BigDecimal = userBalanceRepository.totalCustodyUsd()

    /** The user's USD balance row, or null if they have never had a balance. */
    fun findBalance(user: User): UserBalance? = userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD)

    /** The user's ledger movements, newest first (for the Balance tab). */
    fun recentTransactions(user: User): List<BalanceTransaction> =
        balanceTransactionRepository.findAllByUserIdOrderByCreatedAtDesc(user.id!!)

    /**
     * The rows of [types] under any of [legs], newest first, one page of
     * [size] at a time — what a brand's statement is built from (EG-610).
     *
     * A row is on the page only when it matches a leg in all three parts —
     * reference type, reference id and user: reserves and releases are shared
     * by every holder of a reference, so anything less would put somebody
     * else's money on the asker's statement. One query whatever the number of
     * legs; see [BalanceTransactionRepository.findByLegs].
     *
     * [after] is the last row the caller has already seen, and null for the
     * first page. The ledger is still being written while somebody reads it,
     * so an offset counted from the top of it is wrong twice over: a row
     * arriving above the window pushes a row they have seen onto the next
     * page, and a row leaving it hides one entirely. Anchoring to a row
     * instead makes both impossible (EG-633).
     *
     * The page says whether another follows by asking for one row more than it
     * returns, rather than counting the whole history to page through it once.
     */
    @Transactional(readOnly = true)
    fun ledgerFor(
        legs: Collection<LedgerLeg>,
        types: Set<BalanceTxType>,
        after: LedgerCursor?,
        size: Int,
    ): LedgerPage {
        require(size > 0) { "size must be positive" }

        val asked = legs.distinct()

        if (asked.isEmpty() || types.isEmpty()) return LedgerPage(emptyList(), false)

        asked.forEach { leg ->
            // The legs travel comma-joined; a comma inside one would split it
            // into a different leg rather than fail.
            require(LEG_SEPARATOR !in leg.referenceType && LEG_SEPARATOR !in leg.referenceId) {
                "A ledger reference cannot contain '$LEG_SEPARATOR': $leg"
            }
        }

        val rows =
            balanceTransactionRepository.findByLegs(
                referenceTypes = asked.joinToString(LEG_SEPARATOR) { it.referenceType },
                referenceIds = asked.joinToString(LEG_SEPARATOR) { it.referenceId },
                userIds = asked.joinToString(LEG_SEPARATOR) { it.userId.toString() },
                types = types.map { it.name },
                afterAt = after?.at?.let(Timestamp::from),
                afterId = after?.id,
                limit = size + 1,
            )

        val entries =
            rows.take(size).map {
                LedgerEntry(
                    id = it.getId(),
                    at = it.getAt(),
                    userId = it.getUserId(),
                    nickname = it.getNickname(),
                    type = BalanceTxType.valueOf(it.getType()),
                    amount = it.getAmount(),
                    referenceType = it.getReferenceType(),
                    referenceId = it.getReferenceId(),
                )
            }

        return LedgerPage(entries, rows.size > size)
    }

    /**
     * How many stakes this user's escrow is spread across — a live game, a
     * tournament entry, an open puzzle session all count as one each.
     *
     * The wallet shows the escrowed amount from the balance row and this number
     * beside it ("staked in 2 games"), so the count is derived from the ledger
     * while the money is not: two sources for one figure is how they drift.
     */
    fun openEscrowCount(user: User): Int = balanceTransactionRepository.findOpenEscrowReferences(user.id!!, ESCROW_TYPES).size

    fun hasMoneyOnBalance(
        user: User,
        amount: BigDecimal,
    ): Boolean {
        if (!moneyProperties.enforce) return true

        val balance = userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD)

        return balance != null && balance.availableAmount >= amount
    }

    /** Escrows a game stake. Shorthand for the lobby reference type. */
    fun reserve(
        user: User,
        lobbyGameId: String,
        amount: BigDecimal,
    ) = reserve(user, REF_LOBBY_GAME, lobbyGameId, amount)

    /**
     * Escrows [amount] against an arbitrary reference — a lobby game, a puzzle
     * session, anything that later settles as one pot.
     *
     * [referenceType] is what keeps those escrows apart: releases and settlement
     * replay the ledger for one (type, id) pair, so a puzzle session can never
     * release a game's escrow or the other way round.
     *
     * A zero amount -- a free board's stake -- escrows nothing and writes no
     * row (EG-528). Every reader already took a hold of 0.00 for none: the
     * release, the settlement, the open-escrow count, the round money rule.
     */
    fun reserve(
        user: User,
        referenceType: String,
        referenceId: String,
        amount: BigDecimal,
    ) {
        if (!moneyProperties.enforce || amount.signum() == 0) return

        requireWholeCents(amount)

        val balance = getOrCreate(user.id!!)

        if (balance.availableAmount < amount) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money")
        }

        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(
                    availableAmount = balance.availableAmount.subtract(amount),
                    pendingAmount = balance.pendingAmount.add(amount),
                ),
            )

        record(user, BalanceTxType.GAME_RESERVE, amount.negate(), updated.availableAmount, referenceType, referenceId)
    }

    fun cancelReserve(lobbyGameId: String) = cancelReserve(REF_LOBBY_GAME, lobbyGameId)

    /**
     * Refunds every escrow held under one reference, whoever holds it.
     *
     * Returns whether the ledger actually moved: false when enforcement is off,
     * and false on a re-run, because the first call left nothing held. Callers
     * that go on to tell the player what happened need to know the difference —
     * a result screen saying "balance now $115.50" over money that never moved
     * is worse than one that admits nothing has settled yet.
     */
    fun cancelReserve(
        referenceType: String,
        referenceId: String,
    ): Boolean {
        if (!moneyProperties.enforce) return false

        var released = false

        heldByUser(referenceType, referenceId).forEach { (userId, held) ->
            if (held > BigDecimal.ZERO) {
                releaseReserve(userId, referenceType, referenceId, held)
                released = true
            }
        }

        return released
    }

    /**
     * Refunds only [userId]'s escrow under one reference, leaving everyone
     * else's held.
     *
     * Right when the user holds nothing else under the reference (a moderator
     * bond). Where the reference is shared with other kinds of hold, as a
     * tournament is, this refunds all of them: use [releasePartOfReserve].
     */
    fun cancelReserve(
        userId: Long,
        referenceType: String,
        referenceId: String,
    ) {
        if (!moneyProperties.enforce) return

        val held = heldByUser(referenceType, referenceId)[userId] ?: return

        if (held > BigDecimal.ZERO) releaseReserve(userId, referenceType, referenceId, held)
    }

    /**
     * Gives [userId] back [amount] of what they hold under one reference, no
     * more, and leaves the rest held.
     *
     * The ledger keeps one escrow per person per reference, so a tournament can
     * hold three kinds of money for the same person: their entry fee, the
     * organizer's prize fund and the brand's prize boost. The whole-hold form
     * above would hand all of it back to someone who only withdrew their seat,
     * while the event still advertises the prize and settlement later charges
     * it from their available balance.
     *
     * Not idempotent: the ledger cannot tell the parts of one hold apart, so a
     * second call releases another [amount] out of the other money. The caller
     * must make the release happen once (in a tournament leave, the deleted
     * player row does: a concurrent second delete fails at flush). The cap only
     * bounds the release by the TOTAL hold. If the caller's [amount] exceeds
     * what was reserved for it (enforcement toggled between join and leave),
     * the shortfall comes out of the other hold.
     */
    fun releasePartOfReserve(
        userId: Long,
        referenceType: String,
        referenceId: String,
        amount: BigDecimal,
    ) {
        if (!moneyProperties.enforce) return

        val held = heldByUser(referenceType, referenceId)[userId] ?: return
        val releasable = amount.min(held)

        if (releasable > BigDecimal.ZERO) releaseReserve(userId, referenceType, referenceId, releasable)
    }

    /**
     * Whether anything is still escrowed under [lobbyGameId].
     *
     * A staked rematch escrows both stakes again under the board's one key
     * (`GameService`, GR-SCORE-08), so the last round's escrow must be gone
     * first: [settle] books whatever a player holds beyond the stake as
     * commission, and a leftover would quietly become house revenue in the
     * next round. Always false with enforcement off — nothing is ever held.
     */
    fun holdsEscrow(lobbyGameId: String): Boolean {
        if (!moneyProperties.enforce) return false

        return heldByUser(REF_LOBBY_GAME, lobbyGameId).values.any { it > BigDecimal.ZERO }
    }

    /**
     * Charges [user] the cancel penalty (`money.cancel-penalty`), capped at
     * what they have available, for the game [lobbyGameId]: an abort, or a
     * round voided against them for a first move never made or a seat left
     * before both sides had moved (EG-492). A [BalanceTxType.CANCEL_PENALTY]
     * under the game's reference (EG-528), never escrow: [heldByUser] does not
     * see it.
     */
    fun chargeCancelPenalty(
        user: User,
        lobbyGameId: String,
    ) {
        if (!moneyProperties.enforce) return

        val balance = getOrCreate(user.id!!)
        val charge = balance.availableAmount.min(moneyProperties.cancelPenalty)

        if (charge <= BigDecimal.ZERO) return

        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(availableAmount = balance.availableAmount.subtract(charge)),
            )

        record(user, BalanceTxType.CANCEL_PENALTY, charge.negate(), updated.availableAmount, REF_LOBBY_GAME, lobbyGameId)
    }

    /**
     * Settles a finished, staked game. Idempotent: if the lobby's escrow is
     * already released (a re-run), it does nothing.
     *
     * Every player's escrow is first returned to available; then any priority
     * commission (escrow beyond the stake) is taken as a house fee; then the
     * wager is applied — on a decisive result the loser's stake goes to the
     * winner minus [MoneyProperties.settlementRake], on a draw both stakes simply
     * stay refunded. [winnerUserId] is null for a draw.
     *
     * Returns what the result is worth either way: the arithmetic is the same
     * whether or not the ledger moved, and the caller persists it so the result
     * screen can show the breakdown. [SettlementSummary.settled] says whether
     * money actually changed hands — false when enforcement is off or the escrow
     * was already released.
     */
    @Transactional
    fun settle(
        lobbyGameId: String,
        stake: BigDecimal,
        whiteUserId: Long,
        blackUserId: Long,
        winnerUserId: Long?,
    ): SettlementSummary {
        // A draw refunds both stakes untouched, so there is no rake to report.
        val rake =
            if (winnerUserId == null) {
                BigDecimal.ZERO.setScale(2)
            } else {
                stake.multiply(moneyProperties.settlementRake).setScale(2, RoundingMode.HALF_UP)
            }
        val unsettled = SettlementSummary(stake = stake, rake = rake, settled = false)

        if (!moneyProperties.enforce) return unsettled

        val held = heldByUser(REF_LOBBY_GAME, lobbyGameId)

        if (held.values.none { it > BigDecimal.ZERO }) return unsettled.copy(heldNothing = true)

        held.forEach { (userId, amount) ->
            if (amount > BigDecimal.ZERO) releaseReserve(userId, REF_LOBBY_GAME, lobbyGameId, amount)
        }

        listOf(whiteUserId, blackUserId).forEach { userId ->
            val commission = (held[userId] ?: BigDecimal.ZERO).subtract(stake)

            if (commission > BigDecimal.ZERO) {
                applyToAvailable(userId, commission.negate(), BalanceTxType.COMMISSION, REF_LOBBY_GAME, lobbyGameId)
            }
        }

        if (winnerUserId != null) {
            val loserUserId = if (winnerUserId == whiteUserId) blackUserId else whiteUserId

            applyToAvailable(loserUserId, stake.negate(), BalanceTxType.GAME_LOSS, REF_LOBBY_GAME, lobbyGameId)
            applyToAvailable(winnerUserId, stake.subtract(rake), BalanceTxType.GAME_WIN, REF_LOBBY_GAME, lobbyGameId)
        }

        return SettlementSummary(stake = stake, rake = rake, settled = true)
    }

    /**
     * Settles an n-player pot escrowed under [referenceType]/[referenceId].
     *
     * Releases every participant's escrow first, then applies each one's signed
     * net (payout − entry): positive → [winType], negative → [lossType], zero →
     * no row at all. The house cut is implicit, exactly as in [settle] — the sum
     * debited exceeds the sum credited by the rake the caller already withheld
     * when computing [payouts].
     *
     * Idempotent through the same "no escrow left" guard as [settle], and gated
     * by [MoneyProperties.enforce]. Deliberately NOT built on [credit], which is
     * un-gated by design and would move real money with enforcement off.
     *
     * That guard stops a pot nobody escrowed against, not a pot where only
     * some did. Entries taken while enforcement was off escrow nothing, so a
     * pot that mixes them with entries taken after the switch nets a debit for
     * money that was never collected — charged to the player's own balance.
     * Which is why enforcement is switched only when nothing is held;
     * `docs/money-enforcement.md` says how.
     *
     * [types] relabels one user's row. A pot can hold money from somebody who is
     * not a player — a brand's prize contribution is entered against its billing
     * member, and booking that as [BalanceTxType.TOURNAMENT_LOSS] would tell a
     * paid dashboard the brand lost a tournament. Consulted before the
     * [winType]/[lossType] fallback; every existing caller passes nothing and
     * behaves exactly as before.
     */
    @Transactional
    fun settlePot(
        referenceType: String,
        referenceId: String,
        entries: Map<Long, BigDecimal>,
        payouts: Map<Long, BigDecimal>,
        winType: BalanceTxType,
        lossType: BalanceTxType,
        types: Map<Long, BalanceTxType> = emptyMap(),
    ) {
        if (!moneyProperties.enforce) return

        val held = heldByUser(referenceType, referenceId)

        if (held.values.none { it > BigDecimal.ZERO }) return

        held.forEach { (userId, amount) ->
            if (amount > BigDecimal.ZERO) releaseReserve(userId, referenceType, referenceId, amount)
        }

        (entries.keys + payouts.keys).forEach { userId ->
            val entry = entries[userId] ?: BigDecimal.ZERO
            val payout = payouts[userId] ?: BigDecimal.ZERO
            val net = payout.subtract(entry).setScale(2, RoundingMode.HALF_UP)

            when (net.signum()) {
                1 -> applyToAvailable(userId, net, types[userId] ?: winType, referenceType, referenceId)
                -1 -> applyToAvailable(userId, net, types[userId] ?: lossType, referenceType, referenceId)
                // A user whose entry and payout cancel out writes no row, so an
                // override for them relabels nothing. That is deliberate: a
                // brand whose billing member is also the organizer nets to one
                // row, and one row cannot carry two types.
                else -> Unit
            }
        }
    }

    /**
     * Pays one person out of somebody else's escrow, a slice at a time.
     *
     * Neither existing release fits a mission. [cancelReserve] gives a holder
     * their **whole** hold back, and [settlePot] releases everything under a
     * reference before netting — both are all-or-nothing about one reference,
     * because every other pot in this system settles once, for everybody, at
     * the same moment. A sponsor's mission budget does the opposite: it drips
     * out to individual players over the life of an event, and the hold has to
     * survive each drip.
     *
     * **Refuses rather than clamps.** If the remaining hold is smaller than
     * [amount] this returns false and moves nothing. That refusal is what turns
     * an over-committed mission into an honest "exhausted" instead of a payment
     * from money that is not there — clamping would quietly pay a different
     * number than the one the player was shown.
     *
     * `heldByUser` stays correct across this because the release rides
     * [BalanceTxType.GAME_RESERVE_RELEASE], the type it counts. See
     * `V90__balance_tx_sponsorship_types.sql` for why a bespoke release type
     * would corrupt the "no escrow left" guard for every module at once.
     *
     * Net effect on the holder: pending down by [amount], available unchanged,
     * two rows. On the recipient: available up by [amount], one row.
     */
    @Transactional
    fun payFromReserve(
        holderUserId: Long,
        referenceType: String,
        referenceId: String,
        toUser: User,
        amount: BigDecimal,
        debitType: BalanceTxType,
        creditType: BalanceTxType,
    ): Boolean {
        if (!moneyProperties.enforce) return true
        if (amount <= BigDecimal.ZERO) return false

        val held = heldByUser(referenceType, referenceId)[holderUserId] ?: BigDecimal.ZERO

        if (held < amount) return false

        releaseReserve(holderUserId, referenceType, referenceId, amount)
        applyToAvailable(holderUserId, amount.negate(), debitType, referenceType, referenceId)
        applyToAvailable(toUser.id!!, amount, creditType, referenceType, referenceId)

        return true
    }

    /**
     * Credits an external inflow (a confirmed crypto deposit) to a user's
     * available balance and records it. Deliberately NOT gated by
     * [MoneyProperties.enforce]: deposits must fund balances so game enforcement
     * can be switched on later. Idempotency is the caller's responsibility (the
     * deposit's own lifecycle status), so this just adds and records once.
     */
    @Transactional
    fun credit(
        user: User,
        amount: BigDecimal,
        type: BalanceTxType,
        referenceType: String?,
        referenceId: String?,
    ) {
        val balance = getOrCreate(user.id!!)
        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(availableAmount = balance.availableAmount.add(amount)),
            )

        record(user, type, amount, updated.availableAmount, referenceType, referenceId)
    }

    /**
     * Takes at most [amount] off [user]'s available balance and returns what was
     * actually taken — never negative, never below zero, never touching pending.
     * The shortfall is the caller's problem to cover.
     *
     * This is the only debit primitive in the service, and it is deliberately the
     * forgiving kind. Everything else that moves money down ([settle], [settlePot])
     * does so against an escrow it put there itself, so it knows the funds are
     * present. A clawback has no such guarantee: it reverses a settlement from
     * weeks ago, and the money may have been staked, lost or withdrawn since.
     * Failing, or driving the balance negative, would turn one player's sanction
     * into a debt the platform then has to collect.
     *
     * Not gated by [MoneyProperties.enforce], like [credit] and for the same
     * reason: the caller gates on whether the transaction being reversed actually
     * moved, not on what the flag says today.
     *
     * Writes no ledger row when there is nothing to take — a zero-amount movement
     * is not a movement.
     */
    @Transactional
    fun debitUpTo(
        user: User,
        amount: BigDecimal,
        type: BalanceTxType,
        referenceType: String?,
        referenceId: String?,
    ): BigDecimal {
        if (amount <= BigDecimal.ZERO) return BigDecimal.ZERO

        val balance = getOrCreate(user.id!!)
        val charge = balance.availableAmount.min(amount)

        if (charge <= BigDecimal.ZERO) return BigDecimal.ZERO

        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(availableAmount = balance.availableAmount.subtract(charge)),
            )

        record(user, type, charge.negate(), updated.availableAmount, referenceType, referenceId)

        return charge
    }

    /**
     * Takes exactly [amount] off [user]'s available balance for something they
     * bought (EG-807), or nothing at all: false, with nothing moved and no row
     * written, when available cannot cover it. The caller decides what that
     * refusal reads as.
     *
     * Not gated by [MoneyProperties.enforce], like [reserveForWithdrawal]: the
     * player is spending their own real balance, and a flag that leaves stakes
     * unmoved must not hand out what was bought for nothing. Runs inside the
     * caller's transaction, so whatever the money paid for is written in the
     * same commit or not at all; a concurrent write to the balance loses on
     * its `@Version` and rolls the whole purchase back.
     */
    @Transactional
    fun charge(
        user: User,
        amount: BigDecimal,
        type: BalanceTxType,
        referenceType: String,
        referenceId: String,
    ): Boolean {
        if (amount <= BigDecimal.ZERO) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A charge must be positive")
        }

        requireWholeCents(amount)

        val balance = userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD) ?: return false

        if (balance.availableAmount < amount) return false

        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(availableAmount = balance.availableAmount.subtract(amount)),
            )

        record(user, type, amount.negate(), updated.availableAmount, referenceType, referenceId)

        return true
    }

    /**
     * Holds funds for a pending withdrawal: available → pending. No ledger row —
     * pending is a hold, not a settled move (mirrors a game reserve's economics,
     * finalised only on completion). Throws if the balance can't cover it. Not
     * enforce-gated: a user withdraws their own real balance.
     */
    @Transactional
    fun reserveForWithdrawal(
        user: User,
        totalChargeUsd: BigDecimal,
    ) {
        requireWholeCents(totalChargeUsd)

        val balance = getOrCreate(user.id!!)

        if (balance.availableAmount < totalChargeUsd) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money")
        }

        userBalanceRepository.saveAndFlush(
            balance.copy(
                availableAmount = balance.availableAmount.subtract(totalChargeUsd),
                pendingAmount = balance.pendingAmount.add(totalChargeUsd),
            ),
        )
    }

    /**
     * Returns a held-but-not-sent withdrawal to available (reject /
     * provably-failed tx).
     *
     * Opens no row when there is none. The hold being returned was taken off a
     * row by [reserveForWithdrawal], so there always is one; opening a fresh
     * one here would hand somebody money they never held. Unreachable,
     * therefore, and logged rather than silent: a hold that is not returned
     * leaves money stuck in pending, and nothing but the log would say whose
     * (EG-622).
     */
    @Transactional
    fun releaseWithdrawal(
        user: User,
        totalChargeUsd: BigDecimal,
    ) {
        val balance =
            userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD)
                ?: return log.warn(
                    "No {} balance for user {}: the {} held for a withdrawal was not returned",
                    CURRENCY_USD,
                    user.id,
                    totalChargeUsd.toPlainString(),
                )

        userBalanceRepository.saveAndFlush(
            balance.copy(
                availableAmount = balance.availableAmount.add(totalChargeUsd),
                pendingAmount = balance.pendingAmount.subtract(totalChargeUsd),
            ),
        )
    }

    /**
     * Finalises a completed withdrawal: the held funds leave the platform. Clears
     * the pending hold and writes the one CRYPTO_WITHDRAWAL row (−totalCharge);
     * available was already reduced at reserve time, so the row's balanceAfter is
     * the current available.
     *
     * Opens no row when there is none, for the same reason [releaseWithdrawal]
     * does not: the hold being cleared was taken off a row. Unreachable, and
     * logged rather than silent — money has left the platform on a withdrawal
     * the ledger has no line for, and reconciliation needs to know which one
     * (EG-622).
     */
    @Transactional
    fun settleWithdrawal(
        user: User,
        totalChargeUsd: BigDecimal,
        referenceId: String,
    ) {
        val balance =
            userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD)
                ?: return log.warn(
                    "No {} balance for user {}: the completed withdrawal {} of {} wrote no ledger row",
                    CURRENCY_USD,
                    user.id,
                    referenceId,
                    totalChargeUsd.toPlainString(),
                )

        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(pendingAmount = balance.pendingAmount.subtract(totalChargeUsd)),
            )

        record(user, BalanceTxType.CRYPTO_WITHDRAWAL, totalChargeUsd.negate(), updated.availableAmount, "CryptoWithdrawal", referenceId)
    }

    /**
     * Amount still escrowed under [lobbyGameId] per user: the sum of −amount over
     * this lobby's reserve and release rows (reserves are negative, releases
     * positive), so a fully-released or over-released lobby is ≤ 0.
     */
    private fun heldByUser(
        referenceType: String,
        referenceId: String,
    ): Map<Long, BigDecimal> =
        balanceTransactionRepository
            .findAllByReferenceTypeAndReferenceId(referenceType, referenceId)
            .filter { it.type == BalanceTxType.GAME_RESERVE || it.type == BalanceTxType.GAME_RESERVE_RELEASE }
            .groupBy { it.user.id!! }
            .mapValues { (_, rows) -> rows.fold(BigDecimal.ZERO) { acc, row -> acc.subtract(row.amount) } }

    /**
     * Refuses a hold of a fraction of a cent (EG-692).
     *
     * Balances and the ledger keep cents, and Postgres rounds what it is given:
     * a hold of 5.005 out of 100.00 is stored as 95.00 available and 5.01
     * pending. Its release hands back either the unrounded amount the caller
     * kept (a withdrawal row) or the rounded one the ledger kept (an escrow),
     * and both land on 100.01 — a cent nobody paid, on every cycle. Trailing
     * zeros are not a fraction: 5.010 is 5.01.
     */
    private fun requireWholeCents(amount: BigDecimal) {
        if (amount.stripTrailingZeros().scale() > CENT_SCALE) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Amounts are in whole cents")
        }
    }

    private fun releaseReserve(
        userId: Long,
        referenceType: String,
        referenceId: String,
        amount: BigDecimal,
    ) {
        val balance = userBalanceRepository.findByUserIdAndCurrency(userId, CURRENCY_USD) ?: return

        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(
                    availableAmount = balance.availableAmount.add(amount),
                    pendingAmount = balance.pendingAmount.subtract(amount),
                ),
            )

        record(balance.user, BalanceTxType.GAME_RESERVE_RELEASE, amount, updated.availableAmount, referenceType, referenceId)
    }

    /**
     * Adds the signed [delta] to [userId]'s available balance and writes its
     * ledger line.
     *
     * A credit to somebody with no balance row opens one first (EG-616). A
     * player who has never deposited or staked has none, and every credit out
     * of somebody else's money — a mission reward, a tournament prize — used
     * to stop here after the payer's side was already written: the money left
     * one balance and reached none.
     *
     * A debit from somebody with no row still takes nothing, because there is
     * nothing to take; failing instead would turn a settlement that has always
     * gone through into one that rolls back. It is logged, so the shortfall it
     * leaves in the pot can be reconciled.
     *
     * A zero delta is not a movement and writes nothing — no row opened, no
     * ledger line, and no warning about a balance it never needed. No caller
     * passes one today ([settlePot] and [settle] both skip a net of zero); the
     * branch is here so that whoever does is not told a debit went missing.
     */
    private fun applyToAvailable(
        userId: Long,
        delta: BigDecimal,
        type: BalanceTxType,
        referenceType: String,
        referenceId: String,
    ) {
        if (delta.signum() == 0) return

        val balance =
            userBalanceRepository.findByUserIdAndCurrency(userId, CURRENCY_USD)
                ?: if (delta.signum() > 0) {
                    open(userId)
                } else {
                    log.warn(
                        "No {} balance for user {}: {} {} under {} {} took nothing",
                        CURRENCY_USD,
                        userId,
                        type,
                        delta.toPlainString(),
                        referenceType,
                        referenceId,
                    )

                    return
                }

        val updated =
            userBalanceRepository.saveAndFlush(
                balance.copy(availableAmount = balance.availableAmount.add(delta)),
            )

        record(balance.user, type, delta, updated.availableAmount, referenceType, referenceId)
    }

    /**
     * [userId]'s USD balance row, opening one at zero if they have never had
     * money (EG-616, EG-622).
     *
     * The row is opened by [UserBalanceRepository.insertIfAbsent] and read
     * back — never by a JPA insert whose unique violation is caught. Postgres
     * cannot recover from that violation inside the same transaction: it marks
     * it rollback-only and refuses every later statement, so the catch's
     * re-read fails with it and the whole write rolls back. For a brand-new
     * player's first two writes at once — a welcome bonus while their first
     * deposit is credited, a mission reward beside a tournament prize — the
     * one that loses the insert is money already taken off somebody else, and
     * rolling it back loses it. The conflict-safe insert waits for the other
     * one to commit instead, inserts nothing, and finds its row.
     *
     * Opening a row for a write that then moves nothing (a stake refused for
     * want of funds, a clawback with nothing to take) leaves a zero row
     * behind, exactly as the insert-then-check it replaced did.
     */
    private fun getOrCreate(userId: Long): UserBalance =
        userBalanceRepository.findByUserIdAndCurrency(userId, CURRENCY_USD) ?: open(userId)

    /**
     * Opens [userId]'s balance at zero and returns it, for a caller that has
     * already looked and found none.
     *
     * Separate from [getOrCreate] only so that a credit which has just read
     * the balance row itself does not read it a second time to open one.
     */
    private fun open(userId: Long): UserBalance {
        userBalanceRepository.insertIfAbsent(userId, CURRENCY_USD)

        return checkNotNull(userBalanceRepository.findByUserIdAndCurrency(userId, CURRENCY_USD)) {
            "No $CURRENCY_USD balance for user $userId right after opening one"
        }
    }

    private fun record(
        user: User,
        type: BalanceTxType,
        amount: BigDecimal,
        balanceAfter: BigDecimal,
        referenceType: String?,
        referenceId: String?,
    ) {
        balanceTransactionRepository.save(
            BalanceTransaction(
                user = user,
                type = type,
                amount = amount,
                balanceAfter = balanceAfter,
                referenceType = referenceType,
                referenceId = referenceId,
            ),
        )
    }

    companion object {
        private const val CURRENCY_USD = "USD"

        /** The scale of `user_balances` and `balance_transactions`: cents. */
        private const val CENT_SCALE = 2

        /**
         * Ledger reference types. Public so a module escrowing against one cannot
         * drift from the string this service replays the ledger by.
         */
        const val REF_LOBBY_GAME = "LobbyGame"
        const val REF_PUZZLE_SESSION = "PuzzleSession"
        const val REF_TOURNAMENT = "Tournament"

        /**
         * A proposed pairing, held only while both players confirm their stake.
         * Its own reference type and not [REF_LOBBY_GAME] because there is no
         * lobby game yet — one is created once both have confirmed, and the
         * escrow moves onto it then. A pairing that is declined or times out
         * releases under this reference and leaves nothing behind.
         */
        const val REF_MATCHMAKING = "MatchmakingPairing"

        /**
         * A Tribunal case, for the clawback and refund a guilty verdict produces.
         * Not [REF_LOBBY_GAME]: those rows are replayed by `heldByUser` to work
         * out what escrow is still outstanding, and a fair-play movement is not
         * escrow — filing it there would corrupt that arithmetic.
         */
        const val REF_TRIBUNAL_CASE = "TribunalCase"

        /**
         * A sponsorship campaign, holding its **non-prize** money only — today
         * the platform's service fee.
         *
         * The prize contribution deliberately does NOT ride this reference. It
         * is escrowed under [REF_TOURNAMENT] against the event it will be paid
         * out on, so `settlePot` and `cancelReserve` settle the brand's leg
         * alongside the organizer's with no second settlement path, and "unused
         * budget comes back" falls out of the existing release. Escrow never
         * moves between references: a campaign pool that later became prize
         * money would need a release plus a partial re-reserve, and the window
         * between them is one in which the money is spendable.
         */
        const val REF_SPONSORSHIP = "Sponsorship"

        /**
         * A moderator's good-faith bond, held on their own balance for as long
         * as they moderate.
         *
         * Its own reference type rather than [REF_TRIBUNAL_CASE]: that one
         * carries fair-play movements, which are settlements and not escrow,
         * and a bond IS escrow — one holder, one amount, released whole. The
         * reference id is the user id, so `heldByUser` for this pair has
         * exactly one entry.
         */
        const val REF_MODERATOR_BOND = "ModeratorBond"

        /**
         * A pack of AI analysis credits (EG-807), under the client's
         * idempotency key for the purchase. A sale, not escrow: nothing is
         * ever released under it.
         */
        const val REF_ANALYSIS_CREDIT_PURCHASE = "AnalysisCreditPurchase"

        /**
         * The two types that move escrow and nothing else — the pair
         * `heldByUser` already replays, named once so
         * [openEscrowCount] cannot be handed a settlement type by accident.
         */
        private val ESCROW_TYPES = listOf(BalanceTxType.GAME_RESERVE, BalanceTxType.GAME_RESERVE_RELEASE)

        /** What [ledgerFor]'s legs are joined with on their way to the query. */
        private const val LEG_SEPARATOR = ","
    }
}
