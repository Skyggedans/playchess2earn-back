package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import org.springframework.stereotype.Service
import java.math.BigDecimal

/**
 * The reconciliation quantities, all DB-side (safe to read on a metrics scrape):
 *
 * - [ledgerTotalUsd] — everything we owe users (available + pending).
 * - [unsweptDepositsUsd] — credited funds still sitting on user addresses.
 * - [pendingWithdrawalsUsd] — funds held for in-flight withdrawals.
 *
 * The invariant to alert on: ledger total ≈ on-chain hot-wallet balance +
 * unswept deposits (within rounding dust). Comparing against the real on-chain
 * hot-wallet + deposit-address balances (via RPC) is the documented next step;
 * these DB figures are the ledger side of that comparison and the operational
 * dashboard today.
 */
@Service
class CryptoReconciliationService(
    private val moneyService: MoneyService,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
) {
    fun ledgerTotalUsd(): BigDecimal = moneyService.totalCustodyUsd()

    fun unsweptDepositsUsd(): BigDecimal = cryptoDepositRepository.sumAmountUsdByStatusIn(UNSWEPT_STATUSES)

    fun pendingWithdrawalsUsd(): BigDecimal = cryptoWithdrawalRepository.sumTotalChargeByStatusIn(PENDING_WITHDRAWAL_STATUSES)

    companion object {
        private val UNSWEPT_STATUSES = listOf(CryptoDepositStatus.CREDITED, CryptoDepositStatus.SWEEPING)

        private val PENDING_WITHDRAWAL_STATUSES =
            listOf(
                CryptoWithdrawalStatus.REQUESTED,
                CryptoWithdrawalStatus.APPROVED,
                CryptoWithdrawalStatus.PROCESSING,
            )
    }
}
