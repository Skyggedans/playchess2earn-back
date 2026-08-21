package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoDepositIntentDto
import com.playchess2earn.chess.crypto.dto.toWalletDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The deposit wizard's view of an inbound payment: what was promised, what has
 * arrived, and how far along it is.
 *
 * **Nothing here gates money.** Crediting is untouched — every transfer is
 * credited in full at face value whether it matched an intent, arrived after the
 * window closed, came in the wrong token, or arrived with no intent at all. The
 * minimum below is what the form refuses to *promise*, never what the chain is
 * allowed to deliver. Because of that, attachment can be best-effort: the worst
 * a race between a detection and a cancel can do is draw the wrong screen.
 */
@Service
class CryptoDepositIntentService(
    private val cryptoProperties: CryptoProperties,
    private val cryptoDepositIntentRepository: CryptoDepositIntentRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoAddressService: CryptoAddressService,
    private val moneyService: MoneyService,
    private val responsibleGuard: ResponsibleGuard,
) {
    @Transactional
    fun create(
        user: User,
        network: CryptoNetwork,
        token: CryptoToken,
        expectedAmountUsd: BigDecimal,
    ): CryptoDepositIntentDto {
        if (!cryptoProperties.network(network).enabled) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Network $network is not enabled")
        }

        val minimum = cryptoProperties.network(network).minDepositUsd

        if (expectedAmountUsd < minimum) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Minimum deposit is $minimum")
        }

        // The player's own deposit cap, and any pause they put themselves on.
        // Open intents on OTHER network/token pairs count too: the cap is on
        // what lands, and each of three $500 promises would otherwise pass.
        responsibleGuard.requireDepositAllowed(
            userId = user.id,
            amountUsd = expectedAmountUsd,
            alreadyPromisedUsd = openPromisedUsd(user, network, token),
        )

        // Also the one place a disabled network is refused an address.
        val address = cryptoAddressService.getOrCreate(user, network)

        supersedeOpen(user, network, token)

        val intent =
            CryptoDepositIntent(
                user = user,
                address = address,
                network = network,
                token = token,
                expectedAmountUsd = expectedAmountUsd,
                expiresAt = Date.from(Instant.now().plus(cryptoProperties.deposit.intentTtl)),
            )

        val saved =
            try {
                cryptoDepositIntentRepository.saveAndFlush(intent)
            } catch (_: DataIntegrityViolationException) {
                // Two submissions raced on the partial unique index; the other won.
                openIntent(user, network, token) ?: throw ApiException(
                    HttpStatus.CONFLICT,
                    "A deposit request for this network is already open",
                )
            }

        return toDto(saved)
    }

    /** Idempotent: the wizard can retry a cancel over a flaky connection. */
    @Transactional
    fun cancel(
        user: User,
        id: Long,
    ): CryptoDepositIntentDto {
        val intent = load(user, id)

        if (intent.status != CryptoDepositIntentStatus.OPEN) return toDto(intent)

        return toDto(
            cryptoDepositIntentRepository.save(
                intent.copy(status = CryptoDepositIntentStatus.CANCELLED, closedAt = Date.from(Instant.now())),
            ),
        )
    }

    /**
     * One request's current state.
     *
     * Loading and mapping happen inside one transaction on purpose. The address
     * and the deposits are lazy, `open-in-view` is off, and splitting the two
     * across separate calls hands the controller a detached entity whose next
     * field read is a `LazyInitializationException`.
     */
    @Transactional(readOnly = true)
    fun status(
        user: User,
        id: Long,
    ): CryptoDepositIntentDto = toDto(load(user, id))

    /**
     * The caller's still-open requests, newest first. A list rather than a
     * nullable single because having none is the normal case when the wizard
     * opens cold — a 404 would be wrong and an empty body is awkward to decode.
     */
    @Transactional(readOnly = true)
    fun active(user: User): List<CryptoDepositIntentDto> =
        cryptoDepositIntentRepository
            .findAllByUserIdAndStatusOrderByCreatedAtDesc(
                user.id!!,
                CryptoDepositIntentStatus.OPEN,
                PageRequest.of(0, MAX_LISTED),
            ).map { toDto(it) }

    /** Transfers matched to [intent], oldest first. */
    private fun depositsOf(intent: CryptoDepositIntent): List<CryptoDeposit> =
        cryptoDepositRepository.findAllByIntentIdOrderByCreatedAtAsc(intent.id!!)

    /**
     * Arrivals on the same address and network that matched no intent — the
     * wrong token, or after the window closed. Reported so the wizard never
     * sits on "waiting" while the balance visibly rises.
     */
    private fun unmatchedSince(intent: CryptoDepositIntent): List<CryptoDeposit> =
        cryptoDepositRepository.findAllByUserIdAndNetworkAndIntentIsNullAndCreatedAtAfterOrderByCreatedAtAsc(
            intent.user.id!!,
            intent.network,
            intent.createdAt ?: return emptyList(),
        )

    /**
     * Matches a freshly-detected transfer to the intent it belongs to, if any.
     *
     * Called from the deposit monitors, on a scheduler thread with no
     * Open-Session-In-View: [CryptoDeposit.user] is a detached lazy proxy there,
     * so this may read `user.id` — served by the proxy identifier — and no other
     * field, or it throws `LazyInitializationException` into a catch that
     * swallows it and degrades silently.
     *
     * Deliberately not transactional and deliberately writing nothing: it reads
     * one row and hands back a copy for the caller to persist. The intent row
     * belongs to the HTTP path.
     */
    fun attach(deposit: CryptoDeposit): CryptoDeposit {
        val intent =
            cryptoDepositIntentRepository.findFirstByUserIdAndNetworkAndTokenAndStatusAndExpiresAtAfter(
                deposit.user.id!!,
                deposit.network,
                deposit.token,
                CryptoDepositIntentStatus.OPEN,
                Date.from(Instant.now()),
            ) ?: return deposit

        return deposit.copy(intent = intent)
    }

    /**
     * Everything the wizard draws, in one response — it is polled every few
     * seconds while the screen is open, so splitting the address, the transfers
     * and the balance across separate calls would be paid over and over.
     */
    private fun toDto(intent: CryptoDepositIntent): CryptoDepositIntentDto {
        val deposits = depositsOf(intent)
        val required = cryptoProperties.network(intent.network).confirmationsRequired
        val pending = deposits.filter { it.status == CryptoDepositStatus.DETECTED }

        return CryptoDepositIntentDto(
            id = intent.id!!,
            network = intent.network,
            token = intent.token,
            address = intent.address.address,
            expectedAmountUsd = intent.expectedAmountUsd,
            receivedAmountUsd = receivedUsd(deposits),
            state = state(intent, deposits),
            rejected = deposits.any { it.status == CryptoDepositStatus.FAILED },
            // The user is waiting on the slowest transfer; with none pending the
            // progress is complete rather than zero.
            confirmations = pending.minOfOrNull { it.confirmations } ?: required,
            confirmationsRequired = required,
            minDepositUsd = cryptoProperties.network(intent.network).minDepositUsd,
            explorerTxUrl = cryptoProperties.network(intent.network).explorerTxUrl,
            expiresAt = intent.expiresAt.time,
            createdAt = intent.createdAt?.time,
            deposits = deposits.map { it.toWalletDto() },
            unmatchedDeposits = unmatchedSince(intent).map { it.toWalletDto() },
            balanceUsd = moneyService.findBalance(intent.user)?.availableAmount ?: BigDecimal.ZERO,
        )
    }

    /** What has actually been received against [intent], ignoring failed transfers. */
    fun receivedUsd(deposits: List<CryptoDeposit>): BigDecimal =
        deposits
            .filter { it.status != CryptoDepositStatus.FAILED }
            .fold(BigDecimal.ZERO) { total, deposit -> total.add(deposit.amountUsd) }

    /**
     * What the user should be shown. Pure, so it can be read as a truth table.
     *
     * Money outranks the clock: if anything arrived, the state describes the
     * money, even past [CryptoDepositIntent.expiresAt] — telling someone their
     * deposit expired while it is landing and being credited would be a lie.
     * And a failure never hides a payment that survived; it is reported
     * alongside instead.
     */
    fun state(
        intent: CryptoDepositIntent,
        deposits: List<CryptoDeposit>,
        now: Instant = Instant.now(),
    ): CryptoDepositIntentState {
        val live = deposits.filter { it.status != CryptoDepositStatus.FAILED }
        val received = receivedUsd(deposits)
        val tolerance = cryptoProperties.deposit.matchToleranceUsd
        val expected = intent.expectedAmountUsd
        val pending = live.any { it.status == CryptoDepositStatus.DETECTED }

        return when {
            intent.status == CryptoDepositIntentStatus.CANCELLED -> CryptoDepositIntentState.CANCELLED
            intent.status == CryptoDepositIntentStatus.SUPERSEDED -> CryptoDepositIntentState.SUPERSEDED
            pending -> CryptoDepositIntentState.DETECTED
            received > expected.add(tolerance) -> CryptoDepositIntentState.OVERPAID
            live.isNotEmpty() && received >= expected.subtract(tolerance) -> CryptoDepositIntentState.MATCHED
            live.isNotEmpty() -> CryptoDepositIntentState.PARTIAL
            deposits.isNotEmpty() -> CryptoDepositIntentState.REJECTED
            !intent.expiresAt.toInstant().isAfter(now) -> CryptoDepositIntentState.EXPIRED
            else -> CryptoDepositIntentState.AWAITING
        }
    }

    /** What is promised elsewhere and still uncredited. See the repository. */
    private fun openPromisedUsd(
        user: User,
        network: CryptoNetwork,
        token: CryptoToken,
    ): BigDecimal =
        cryptoDepositIntentRepository.sumOpenExpectedUsdExcluding(
            userId = user.id ?: return BigDecimal.ZERO,
            status = CryptoDepositIntentStatus.OPEN,
            now = Date(),
            network = network,
            token = token,
        )

    private fun supersedeOpen(
        user: User,
        network: CryptoNetwork,
        token: CryptoToken,
    ) {
        val closedAt = Date.from(Instant.now())

        cryptoDepositIntentRepository
            .findAllByUserIdAndNetworkAndTokenAndStatus(
                user.id!!,
                network,
                token,
                CryptoDepositIntentStatus.OPEN,
            ).forEach {
                cryptoDepositIntentRepository.save(
                    it.copy(status = CryptoDepositIntentStatus.SUPERSEDED, closedAt = closedAt),
                )
            }

        cryptoDepositIntentRepository.flush()
    }

    private fun openIntent(
        user: User,
        network: CryptoNetwork,
        token: CryptoToken,
    ): CryptoDepositIntent? =
        cryptoDepositIntentRepository
            .findAllByUserIdAndNetworkAndTokenAndStatus(user.id!!, network, token, CryptoDepositIntentStatus.OPEN)
            .firstOrNull()

    /**
     * Someone else's intent is a 404, not a 403 — a 403 would confirm the row
     * exists, which is an existence oracle over another player's wallet.
     */
    private fun load(
        user: User,
        id: Long,
    ): CryptoDepositIntent {
        val intent =
            cryptoDepositIntentRepository
                .findById(id)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "Deposit request $id not found") }

        if (intent.user.id != user.id) throw ApiException(HttpStatus.NOT_FOUND, "Deposit request $id not found")

        return intent
    }

    companion object {
        private const val MAX_LISTED = 20
    }
}
