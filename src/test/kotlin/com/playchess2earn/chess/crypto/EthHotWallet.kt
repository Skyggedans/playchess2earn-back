package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoErc20
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.redisson.api.RedissonClient
import org.web3j.crypto.Credentials
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The ETH send path as each replica builds it, on one Redis and one
 * [FakeEthChain] (EG-514). Every [nonces] call is another replica's manager.
 * Withdrawals live in [rows], and [saves] keeps every save in order. The
 * sender's claim and its release are conditional updates of [rows], decided
 * on the row as it is there, as Postgres decides them (EG-581).
 */
class EthHotWallet(
    val chain: FakeEthChain,
    private val redisson: RedissonClient,
) {
    val properties =
        CryptoProperties(
            networks =
                CryptoProperties.Networks(
                    eth =
                        CryptoProperties.Network(
                            enabled = true,
                            chainId = FakeEthChain.CHAIN_ID,
                            confirmationsRequired = CONFIRMATIONS,
                            hotWalletAddress = HOT.address,
                            hotWalletPrivateKey = HOT_KEY,
                            tokens = CryptoProperties.Tokens(usdt = CryptoProperties.TokenSpec(USDT, 6)),
                        ),
                ),
        )

    private val secrets = CryptoEnvSecretProvider(properties)

    val rows = ConcurrentHashMap<Long, CryptoWithdrawal>()
    val saves = CopyOnWriteArrayList<CryptoWithdrawal>()
    val repository: CryptoWithdrawalRepository = mock(CryptoWithdrawalRepository::class.java)

    init {
        given(repository.save(nn(any(CryptoWithdrawal::class.java)))).willAnswer {
            val row = it.getArgument<CryptoWithdrawal>(0)

            saves += row
            rows[row.id!!] = row

            row
        }
        given(repository.findAllByStatus(nn(any(CryptoWithdrawalStatus::class.java)))).willAnswer { call ->
            rows.values.filter { it.status == call.getArgument(0) }.sortedBy { it.id }
        }
        given(repository.findAllByStatusOrderByCreatedAtAsc(nn(any(CryptoWithdrawalStatus::class.java)))).willAnswer { call ->
            rows.values.filter { it.status == call.getArgument(0) }.sortedBy { it.id }
        }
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

    fun nonces() = CryptoNonceManager(chain.web3j, redisson, properties)

    fun sender(nonces: CryptoNonceManager = nonces()) = CryptoEthWithdrawalSender(chain.web3j, properties, secrets, nonces, repository)

    fun sweeper(
        nonces: CryptoNonceManager,
        deposits: CryptoDepositRepository,
    ) = CryptoEthSweeper(chain.web3j, properties, mock(CryptoMasterSeedService::class.java), secrets, nonces, deposits)

    fun approved(id: Long = 5L): CryptoWithdrawal =
        CryptoWithdrawal(
            id = id,
            user = USER,
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = RECIPIENT,
            amount = BigDecimal("100"),
            amountUsd = BigDecimal("100"),
            feeUsd = BigDecimal("1"),
            totalChargeUsd = BigDecimal("100"),
            netAmount = BigDecimal("99"),
            status = CryptoWithdrawalStatus.APPROVED,
        ).also { rows[id] = it }

    /** The mined token transfers that paid [withdrawal]'s recipient its net amount. */
    fun payouts(withdrawal: CryptoWithdrawal): Int {
        val transfer = CryptoErc20.transferData(withdrawal.toAddress, withdrawal.netAmount.movePointRight(6).toBigInteger())

        return chain.minedTransactions().count { it.to == USDT.lowercase() && it.data.equals(transfer, ignoreCase = true) }
    }

    /** Signs a plain transfer from the hot wallet at [nonce], as another sender on the same wallet would. */
    fun sendOther(
        nonce: BigInteger,
        gasPrice: BigInteger = chain.gasPrice,
    ): String = chain.sendFrom(HOT, nonce, gasPrice = gasPrice)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    companion object {
        /** Anvil's first account: a well-known test key, never a real wallet. */
        const val HOT_KEY = "0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"
        val HOT: Credentials = Credentials.create(HOT_KEY)

        const val USDT = "0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512"
        const val RECIPIENT = "0x70997970C51812dc3A010C7d01b50e0d17dc79C8"
        const val CONFIRMATIONS = 3

        val USER = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    }
}
