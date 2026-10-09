package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.DepositCreditedEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.RoundingMode


/**
 * Bridges a confirmed deposit into the USD ledger. The ledger itself lives in the
 * `money` module — this only calls [MoneyService.credit] (its public API) and
 * advances the deposit's lifecycle, so `crypto → money` stays a clean one-way
 * dependency.
 *
 * Double-credit safety has three layers: the CONFIRMED-only status guard here,
 * the surrounding @Transactional, and the fact that the deposit monitor runs
 * under a @SchedulerLock (single instance cluster-wide), so credits are never
 * concurrent.
 */
@Service
class CryptoBalanceService(
    private val moneyService: MoneyService,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    @Transactional
    fun creditDeposit(deposit: CryptoDeposit) {
        if (deposit.status != CryptoDepositStatus.CONFIRMED) return

        // Floor the frozen USD (18,4) to the ledger's 2dp — never credit more than
        // was received; the sub-cent dust stays reconcilable against on-chain.
        val creditUsd = deposit.amountUsd.setScale(2, RoundingMode.DOWN)

        moneyService.credit(
            user = deposit.user,
            amount = creditUsd,
            type = BalanceTxType.CRYPTO_DEPOSIT,
            referenceType = "CryptoDeposit",
            referenceId = deposit.id?.toString(),
        )

        cryptoDepositRepository.save(deposit.copy(status = CryptoDepositStatus.CREDITED))

        // The chain confirms on its own schedule, long after the user closed the
        // deposit screen. Without this the only way to learn the money landed is
        // to keep reloading the wallet page.
        eventPublisher.publishEvent(
            DepositCreditedEvent(
                userId = deposit.user.id!!,
                amountUsd = creditUsd,
                token = deposit.token.name,
                network = deposit.network.name,
                depositId = deposit.id,
            ),
        )
    }
}
