package com.playchess2earn.chess.crypto

import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/**
 * A mocked [CryptoWithdrawalRepository] over the withdrawals in [rows], for
 * the payout senders' tests. A save lands in [rows]. The sender's claim and
 * its release are conditional updates of [rows], decided on the row as it is
 * there, as Postgres decides them (EG-581). A read under the row's lock reads
 * the row as it is there too (EG-582), and so does the list of one user's
 * rows in a status, which the KYC release reads (EG-587).
 */
class WithdrawalRows {
    val rows = ConcurrentHashMap<Long, CryptoWithdrawal>()
    val repository: CryptoWithdrawalRepository = mock(CryptoWithdrawalRepository::class.java)

    init {
        given(repository.save(nn(any(CryptoWithdrawal::class.java)))).willAnswer {
            val row = it.getArgument<CryptoWithdrawal>(0)

            rows[row.id!!] = row

            row
        }
        given(repository.findAllByUserIdAndStatus(anyLong(), nn(any(CryptoWithdrawalStatus::class.java)))).willAnswer { call ->
            rows.values.filter { it.user.id == call.getArgument<Long>(0) && it.status == call.getArgument<CryptoWithdrawalStatus>(1) }.sortedBy { it.id }
        }
        given(repository.findAllByStatus(nn(any(CryptoWithdrawalStatus::class.java)))).willAnswer { call ->
            rows.values.filter { it.status == call.getArgument(0) }.sortedBy { it.id }
        }
        given(repository.findAllByStatusOrderByCreatedAtAscIdAsc(nn(any(CryptoWithdrawalStatus::class.java)))).willAnswer { call ->
            rows.values.filter { it.status == call.getArgument(0) }.sortedBy { it.id }
        }
        given(repository.findByIdForUpdate(anyLong())).willAnswer { rows[it.getArgument<Long>(0)] }
        given(repository.claimForBroadcast(anyLong(), anyString(), any(), any(), nn(any(Date::class.java)), nn(any(Date::class.java))))
            .willAnswer { call ->
                update(call.getArgument(0)) { row ->
                    row.takeIf { it.status == CryptoWithdrawalStatus.APPROVED && it.txHash == null }?.copy(
                        status = CryptoWithdrawalStatus.PROCESSING,
                        txHash = call.getArgument(1),
                        nonce = call.getArgument(2),
                        rawTx = call.getArgument(3),
                        submittedAt = call.getArgument(4),
                        updatedAt = call.getArgument(5),
                    )
                }
            }
        given(repository.releaseClaim(anyLong(), anyString(), nn(any(Date::class.java)))).willAnswer { call ->
            update(call.getArgument(0)) { row ->
                row.takeIf { it.status == CryptoWithdrawalStatus.PROCESSING && it.txHash == call.getArgument(1) }?.copy(
                    status = CryptoWithdrawalStatus.APPROVED,
                    txHash = null,
                    nonce = null,
                    rawTx = null,
                    submittedAt = null,
                    updatedAt = call.getArgument(2),
                )
            }
        }
    }

    /** Writes what [change] makes of row [id], unless it makes nothing: the rows the update touched, 1 or 0. */
    private fun update(
        id: Long,
        change: (CryptoWithdrawal) -> CryptoWithdrawal?,
    ): Int {
        var touched = 0

        rows.computeIfPresent(id) { _, row ->
            change(row)?.also { touched = 1 } ?: row
        }

        return touched
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
