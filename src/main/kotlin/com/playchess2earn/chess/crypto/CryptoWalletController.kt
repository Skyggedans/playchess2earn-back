package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoAutoWithdrawalDto
import com.playchess2earn.chess.crypto.dto.CryptoAutoWithdrawalRequestDto
import com.playchess2earn.chess.crypto.dto.CryptoBalanceDto
import com.playchess2earn.chess.crypto.dto.CryptoDepositAddressDto
import com.playchess2earn.chess.crypto.dto.CryptoDepositDto
import com.playchess2earn.chess.crypto.dto.CryptoDepositIntentDto
import com.playchess2earn.chess.crypto.dto.CryptoDepositLimitDto
import com.playchess2earn.chess.crypto.dto.CryptoDepositIntentRequestDto
import com.playchess2earn.chess.crypto.dto.CryptoNetworkDto
import com.playchess2earn.chess.crypto.dto.CryptoTransactionDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalCodeDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalQuoteDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.crypto.dto.toDto
import com.playchess2earn.chess.crypto.dto.toWalletDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleDepositHeadroom
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

/**
 * User-facing wallet endpoints. Both require authentication (covered by the
 * catch-all `authenticated` rule in WebSecurityConfig) and resolve the caller
 * through Spring Security, the same as every other authenticated controller.
 *
 * An account lock is answered here by its kind (EG-782, [CryptoWalletLockGuard]):
 * the history and the withdrawal endpoints refuse a BAN and serve a FREEZE,
 * and the deposit endpoints refuse both. The balance and the cancel of a
 * filed withdrawal stay open under either — one only shows the money, the
 * other only keeps it where it already is.
 */
@RestController
@RequestMapping("/wallet")
class CryptoWalletController(
    private val cryptoAddressService: CryptoAddressService,
    private val cryptoWithdrawalService: CryptoWithdrawalService,
    private val cryptoWithdrawalConfirmationService: CryptoWithdrawalConfirmationService,
    private val cryptoDepositIntentService: CryptoDepositIntentService,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoProperties: CryptoProperties,
    private val moneyService: MoneyService,
    private val userService: UserService,
    private val cryptoAutoWithdrawalService: CryptoAutoWithdrawalService,
    private val geoGuard: GeoGuard,
    private val responsiblePlayPort: ResponsiblePlayPort,
    private val walletLockGuard: CryptoWalletLockGuard,
) {
    /**
     * The caller's off-chain USD balance, split into what they can spend, what
     * is staked in live games and what is already filed for withdrawal.
     *
     * The held total is one column on the balance row, so the two halves are
     * told apart by asking the withdrawals for their side and calling the rest
     * escrow. Floored at zero: a rounding difference must read as "nothing
     * staked", never as negative money.
     */
    @GetMapping("/balance")
    fun balance(authentication: Authentication): CryptoBalanceDto {
        val user = userService.getAuthenticatedUser(authentication)
        val balance = moneyService.findBalance(user)
        val pending = balance?.pendingAmount ?: BigDecimal.ZERO
        val hold = cryptoWithdrawalService.pendingHold(user)

        return CryptoBalanceDto(
            availableUsd = balance?.availableAmount ?: BigDecimal.ZERO,
            pendingUsd = pending,
            escrowUsd = pending.subtract(hold.usd).max(BigDecimal.ZERO),
            escrowStakeCount = moneyService.openEscrowCount(user),
            pendingWithdrawalUsd = hold.usd,
            pendingWithdrawalCount = hold.count,
            currency = balance?.currency ?: "USD",
        )
    }

    /** The caller's ledger movements, newest first. */
    @GetMapping("/transactions")
    fun transactions(authentication: Authentication): List<CryptoTransactionDto> {
        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        return moneyService.recentTransactions(user).map { it.toWalletDto() }
    }

    /** The caller's inbound deposits, newest first. */
    @GetMapping("/deposits")
    fun deposits(authentication: Authentication): List<CryptoDepositDto> {
        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        return cryptoDepositRepository.findAllByUserIdOrderByCreatedAtDesc(user.id!!).map { it.toWalletDto() }
    }

    /**
     * The networks this deployment currently accepts. The client offers only
     * these, so it never asks for a disabled chain (which is a 400).
     */
    @GetMapping("/networks")
    fun networks(): List<CryptoNetworkDto> {
        val withdrawal = cryptoProperties.withdrawal

        return CryptoNetwork.entries
            .filter { cryptoProperties.network(it).enabled }
            .map {
                val network = cryptoProperties.network(it)

                CryptoNetworkDto(
                    network = it,
                    supportedTokens = listOf(CryptoToken.USDT, CryptoToken.USDC),
                    confirmationsRequired = network.confirmationsRequired,
                    withdrawalFeeUsd = withdrawal.feeUsd,
                    minWithdrawalUsd = cryptoWithdrawalService.minAmountUsd(withdrawal),
                    dailyWithdrawalLimitUsd = withdrawal.dailyLimitUsd,
                    explorerTxUrl = network.explorerTxUrl,
                    withdrawalEtaMinutes = network.withdrawalEtaMinutes,
                )
            }
    }

    /**
     * What a withdrawal would cost the caller, so the form can show the fee and
     * what actually arrives before anything is submitted. [amount] is optional:
     * without it this is just the limits.
     */
    @GetMapping("/withdrawal-quote")
    fun withdrawalQuote(
        authentication: Authentication,
        @RequestParam network: CryptoNetwork,
        @RequestParam(required = false) amount: BigDecimal?,
    ): CryptoWithdrawalQuoteDto {
        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        return cryptoWithdrawalService.quote(user, network, amount)
    }

    /** Returns the caller's address for [network], deriving it on first request. */
    @GetMapping("/deposit-address")
    fun depositAddress(
        authentication: Authentication,
        @RequestParam network: CryptoNetwork,
    ): CryptoDepositAddressDto {
        geoGuard.requireRealMoneyAllowed()

        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireDepositsOpen(user)

        // The caller's own deposit cap rides along, so the amount step can draw
        // its usage bar and refuse over-cap amounts without a second request.
        // The address list below deliberately does not carry it: it is a
        // reference view, and the cap belongs to the form that is about to use it.
        return toDto(
            cryptoAddressService.getOrCreate(user, network),
            user.id?.let { responsiblePlayPort.bindingDepositHeadroom(it) },
        )
    }

    /** Every address already issued to the caller. */
    @GetMapping("/deposit-addresses")
    fun depositAddresses(authentication: Authentication): List<CryptoDepositAddressDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return cryptoAddressService.getUserAddresses(user).map { toDto(it) }
    }

    /**
     * Opens a deposit request: what the caller is about to send, so the wizard
     * can show it landing and name an under- or overpayment. Replaces any
     * request already open for the same network and token.
     *
     * It promises nothing about what the chain will do — an inbound transfer is
     * credited in full whether it matches this or not.
     */
    @PostMapping("/deposit-intents")
    fun createDepositIntent(
        authentication: Authentication,
        @Valid @RequestBody dto: CryptoDepositIntentRequestDto,
    ): CryptoDepositIntentDto {
        // Money IN is gated; money OUT deliberately is not. A player who has
        // travelled into a closed jurisdiction must still be able to take their
        // own balance with them -- otherwise a compliance wall becomes a freeze,
        // which is the exact thing the lockout screen's money card promises
        // against.
        geoGuard.requireRealMoneyAllowed()

        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireDepositsOpen(user)

        return cryptoDepositIntentService.create(user, dto.network, dto.token, dto.expectedAmountUsd)
    }

    /**
     * The caller's still-open deposit requests, newest first — how the wizard
     * picks up where it left off after a reload.
     *
     * A list rather than a nullable single: having none is the normal case when
     * the screen opens cold, so a 404 would be wrong and an empty body awkward
     * to decode.
     */
    @GetMapping("/deposit-intents")
    fun depositIntents(authentication: Authentication): List<CryptoDepositIntentDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return cryptoDepositIntentService.active(user)
    }

    /** One deposit request's current state. This is what the wizard polls. */
    @GetMapping("/deposit-intents/{id}")
    fun depositIntent(
        authentication: Authentication,
        @PathVariable id: Long,
    ): CryptoDepositIntentDto {
        val user = userService.getAuthenticatedUser(authentication)

        return cryptoDepositIntentService.status(user, id)
    }

    /** Closes a deposit request so the caller can start over. Idempotent. */
    @PostMapping("/deposit-intents/{id}/cancel")
    fun cancelDepositIntent(
        authentication: Authentication,
        @PathVariable id: Long,
    ): CryptoDepositIntentDto {
        val user = userService.getAuthenticatedUser(authentication)

        return cryptoDepositIntentService.cancel(user, id)
    }

    /**
     * E-mails a code for one exact withdrawal.
     *
     * The quote is asked first so nobody is sent a code for a withdrawal the
     * server is going to refuse anyway. That pre-check cannot drift from
     * enforcement because it IS [CryptoWithdrawalService.quote], the same
     * function the form draws itself from — and it is a courtesy, not the gate:
     * the gate is still `create`.
     *
     * With `awaitVerification`, a request whose one refusal is the
     * no-verification allowance gets its code too: `create` files it to wait
     * for the identity check, and asks for the code as for any other (EG-587).
     * One already waiting gets `create`'s 409 instead, before a code is sent.
     *
     * 404 while the confirmation is switched off: nothing would check the code,
     * and the client reads a 404 as "this server has no code step" (EG-593).
     *
     * No GeoGuard, like the withdrawal itself: money out is never geo-gated.
     */
    @PostMapping("/withdrawal-code")
    fun requestWithdrawalCode(
        authentication: Authentication,
        @Valid @RequestBody dto: CryptoWithdrawalRequestDto,
    ): CryptoWithdrawalCodeDto {
        if (!cryptoProperties.withdrawal.confirmation.enabled) {
            throw ApiException(HttpStatus.NOT_FOUND, "Withdrawal confirmation is not enabled")
        }

        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        val quote = cryptoWithdrawalService.quote(user, dto.network, dto.amount)

        if (!quote.withdrawalsEnabled) {
            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, quote.rejectionReason ?: "Withdrawals are disabled")
        }

        // The allowance is the last refusal the quote checks, so when it is
        // the one reported it is the only one there is.
        val isDeferred = dto.awaitVerification && quote.rejectionCode == ApiErrorCode.KYC_ALLOWANCE_EXCEEDED.name

        if (!quote.valid && !isDeferred) {
            throw ApiException(HttpStatus.BAD_REQUEST, quote.rejectionReason ?: "That withdrawal cannot go through")
        }

        if (isDeferred) cryptoWithdrawalService.requireNoneAwaitingKyc(user)

        return cryptoWithdrawalConfirmationService.issue(user, dto)
    }

    /** Requests a withdrawal to an external address; funds are held immediately. */
    @PostMapping("/withdraw")
    fun withdraw(
        authentication: Authentication,
        @Valid @RequestBody dto: CryptoWithdrawalRequestDto,
    ): CryptoWithdrawalDto {
        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        return cryptoWithdrawalService.view(cryptoWithdrawalService.create(user, dto))
    }

    /**
     * Calls back one of the caller's withdrawals while nobody has approved or
     * sent it; the money is back in available at once. 404 for a withdrawal
     * that is not the caller's, 409 `WITHDRAWAL_NOT_CANCELLABLE` once it is too
     * late.
     *
     * No GeoGuard, like the withdrawal itself: money out is never geo-gated, and
     * a cancel only keeps the money where it already is.
     */
    @PostMapping("/withdrawals/{id}/cancel")
    fun cancel(
        authentication: Authentication,
        @PathVariable id: Long,
    ): CryptoWithdrawalDto {
        val user = userService.getAuthenticatedUser(authentication)

        return cryptoWithdrawalService.view(cryptoWithdrawalService.cancel(user, id))
    }

    /** The caller's withdrawal history, newest first. */
    @GetMapping("/withdrawals")
    fun withdrawals(authentication: Authentication): List<CryptoWithdrawalDto> {
        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        return cryptoWithdrawalService.views(cryptoWithdrawalService.history(user))
    }

    /** The caller's standing auto-withdrawal instruction, with what the form needs to draw. */
    @GetMapping("/auto-withdrawal")
    fun autoWithdrawal(authentication: Authentication): CryptoAutoWithdrawalDto {
        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        val instruction = cryptoAutoWithdrawalService.find(user)

        // Filtered against the currently-enabled networks: an address the user was
        // once paid out to on a network since switched off would otherwise be
        // offered as a choice, and picking it is a guaranteed 400 from save().
        val availableAddresses =
            cryptoAutoWithdrawalService
                .payoutAddresses(user)
                .filter { cryptoProperties.network(it.network).enabled }
                .map { it.toDto() }

        return CryptoAutoWithdrawalDto(
            enabled = instruction?.enabled ?: false,
            thresholdUsd = instruction?.thresholdUsd,
            network = instruction?.network,
            token = instruction?.token,
            toAddress = instruction?.toAddress,
            minThresholdUsd = cryptoAutoWithdrawalService.minThresholdUsd(),
            availableAddresses = availableAddresses,
        )
    }

    /** Replaces the caller's standing instruction. */
    @PutMapping("/auto-withdrawal")
    fun saveAutoWithdrawal(
        authentication: Authentication,
        @Valid @RequestBody dto: CryptoAutoWithdrawalRequestDto,
    ): CryptoAutoWithdrawalDto {
        val user = userService.getAuthenticatedUser(authentication)

        walletLockGuard.requireWalletOpen(user)

        cryptoAutoWithdrawalService.save(
            user = user,
            enabled = dto.enabled,
            thresholdUsd = dto.thresholdUsd,
            network = dto.network,
            token = dto.token,
            toAddress = dto.toAddress,
        )

        return autoWithdrawal(authentication)
    }

    private fun toDto(
        address: CryptoAddress,
        headroom: ResponsibleDepositHeadroom? = null,
    ) = CryptoDepositAddressDto(
            network = address.network,
            address = address.address,
            supportedTokens = listOf(CryptoToken.USDT, CryptoToken.USDC),
            confirmationsRequired = cryptoProperties.network(address.network).confirmationsRequired,
            minDepositUsd = cryptoProperties.network(address.network).minDepositUsd,
            responsible = headroom?.let {
                CryptoDepositLimitDto(
                    period = it.period,
                    capUsd = it.capUsd,
                    usedUsd = it.usedUsd,
                    remainingUsd = it.remainingUsd,
                    resetsAt = it.resetsAt.time,
                    setAt = it.setAt?.time,
                )
            },
        )
}
