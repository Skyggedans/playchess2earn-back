package com.playchess2earn.chess.crypto

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration

/**
 * All crypto-wallet configuration, bound from the `crypto:` block.
 *
 * Every nested type is a data class with defaults so relaxed constructor binding
 * works (a nested class missing a default silently breaks binding). Secrets
 * ([masterMnemonic], [Network.hotWalletPrivateKey]) come from the environment and
 * must never be logged. Networks default to `enabled = false`, so the wallet is
 * dormant until a network is explicitly turned on with a real RPC/API endpoint.
 */
@ConfigurationProperties(prefix = "crypto")
data class CryptoProperties(
    val masterMnemonic: String = "",
    val mnemonicPassphrase: String = "",
    /**
     * TESTNET or MAINNET; required while either network is enabled, and held
     * to the chain settings and the database's own mark by
     * [CryptoNetworkModeGuard] (EG-851).
     */
    val networkMode: CryptoNetworkMode? = null,
    val networks: Networks = Networks(),
    val withdrawal: Withdrawal = Withdrawal(),
    val autoWithdrawal: AutoWithdrawal = AutoWithdrawal(),
    val deposit: Deposit = Deposit(),
) {
    fun network(network: CryptoNetwork): Network =
        when (network) {
            CryptoNetwork.ETH -> networks.eth
            CryptoNetwork.TRX -> networks.trx
        }

    data class Networks(
        val eth: Network = Network(),
        val trx: Network = Network(),
    )

    /**
     * One shape for both chains. ETH uses [rpcUrl]/[chainId]; TRX uses
     * [apiUrl]/[apiKey] (TronGrid). Fields not applicable to a chain simply keep
     * their defaults.
     */
    data class Network(
        val enabled: Boolean = false,
        val rpcUrl: String = "",
        val apiUrl: String = "",
        val apiKey: String = "",
        /**
         * A second, independent source a deposit is checked against before it
         * is credited (EG-860): ETH_VERIFY_RPC_URL, an Ethereum JSON-RPC node,
         * or TRX_VERIFY_API_URL, a TRON node with the solidity API. Blank
         * credits on the monitor's node alone, which MAINNET refuses.
         */
        val verifyUrl: String = "",
        val chainId: Long = 1,
        val confirmationsRequired: Int = 12,
        val hotWalletAddress: String = "",
        val hotWalletPrivateKey: String = "",
        val pollIntervalSeconds: Long = 30,
        val sweepThresholdUsd: BigDecimal = BigDecimal("10.00"),
        /**
         * Advisory floor for a deposit intent — what the form refuses to promise.
         * Never a gate on an inbound transfer: anything that arrives is credited
         * in full. Worth tracking [sweepThresholdUsd], since a deposit below that
         * sits unswept on the user's address indefinitely.
         */
        val minDepositUsd: BigDecimal = BigDecimal("10.00"),
        val syncLagBlocksWarn: Long = 50,
        val hotWalletMinNative: BigDecimal = BigDecimal.ZERO,
        /**
         * Where a transaction on this chain can be looked at, with `{tx}` where
         * the hash goes. Blank hides the link rather than producing a dead one.
         * Explorers disagree on URL shape, so this is a template, not a host.
         */
        val explorerTxUrl: String = "",
        /** Minutes a payout takes on this chain once it is sent: the network's time, not the review queue's. */
        val withdrawalEtaMinutes: Int = 5,
        val tokens: Tokens = Tokens(),
        /**
         * Connect and read timeout of each TronGrid call (EG-520), and the
         * bound on each whole ETH JSON-RPC call (EG-514), from which the hot
         * wallet's lock lease is checked.
         */
        val requestTimeout: Duration = Duration.ofSeconds(10),
        /**
         * How long a send waits for the hot wallet's cluster lock before it
         * gives up until the next tick (ETH only, EG-514).
         */
        val hotWalletLockWait: Duration = Duration.ofSeconds(30),
        /**
         * How long the hot wallet's lock outlives a holder that never lets go
         * (ETH only, EG-514). It must outlast every node call made under it,
         * which [CryptoNonceManager] checks at start.
         */
        val hotWalletLockLease: Duration = Duration.ofSeconds(60),
        /**
         * How long the nonce stored after the last send may stay ahead of the
         * chain's pending count before it is taken for a gap — a nonce whose
         * transaction never reached the chain (ETH only, EG-514).
         */
        val nonceGapAfter: Duration = Duration.ofMinutes(10),
    )

    data class Tokens(
        val usdt: TokenSpec = TokenSpec(),
        val usdc: TokenSpec = TokenSpec(),
    ) {
        fun spec(token: CryptoToken): TokenSpec =
            when (token) {
                CryptoToken.USDT -> usdt
                CryptoToken.USDC -> usdc
            }
    }

    data class TokenSpec(
        val contractAddress: String = "",
        val decimals: Int = 6,
    )

    data class Withdrawal(
        val enabled: Boolean = true,
        /** 0 = every withdrawal needs manual admin approval. */
        val autoApproveThresholdUsd: BigDecimal = BigDecimal.ZERO,
        /** Above this, a withdrawal always needs manual approval regardless of the auto threshold. */
        val manualApprovalCeilingUsd: BigDecimal = BigDecimal("10000.00"),
        /** Per-user rolling 24h cap. */
        val dailyLimitUsd: BigDecimal = BigDecimal("1000.00"),
        /** Flat USD fee taken out of the withdrawn amount (covers the network fee). */
        val feeUsd: BigDecimal = BigDecimal("1.00"),
        /**
         * Floor for a withdrawal request. The effective minimum is
         * `max(this, feeUsd + 0.01)` — one rule instead of two that can drift,
         * so no configuration can produce a zero or negative broadcast.
         */
        val minAmountUsd: BigDecimal = BigDecimal("5.00"),
        val confirmation: Confirmation = Confirmation(),
        /**
         * How many times a withdrawal whose transaction can never be mined —
         * another transaction took its nonce — is sent again by itself before
         * it goes back to an admin (EG-514).
         */
        val maxResends: Int = 3,
        /** How many hours a manual review usually takes; the status screen promises no more than this. */
        val reviewEtaHours: Int = 2,
    )

    /**
     * Confirming a withdrawal with a code sent to the address of record.
     *
     * Independent of KYC — it applies to verified and unverified accounts alike,
     * and neither feature's switch touches the other. Off by default, like
     * everything here that can refuse a request: the deploy that lands the
     * endpoint must not simultaneously start 400-ing every client in the field.
     *
     * Every field defaulted; relaxed binding silently breaks on a nested class
     * with a parameter that has none.
     */
    data class Confirmation(
        val enabled: Boolean = false,
        val ttl: Duration = Duration.ofMinutes(10),
        val codeLength: Int = 6,
        val maxAttempts: Int = 5,
        val resendCooldown: Duration = Duration.ofSeconds(60),
        /**
         * Codes per account per hour.
         *
         * With [maxAttempts], this is the lockout: five codes times five guesses
         * is twenty-five attempts an hour against a space of a million, so no
         * separate lockout table and no second dial to keep consistent.
         */
        val maxPerHour: Int = 5,
    )

    /**
     * Its own kill switch, independent of [Withdrawal.enabled]: that one also
     * stops every manual withdrawal, which is a bigger hammer than an operator
     * chasing one runaway standing instruction (or every one of them) should
     * have to reach for. [com.playchess2earn.chess.crypto.schedulers.CryptoAutoWithdrawalSchedule]
     * checks both.
     */
    data class AutoWithdrawal(
        val enabled: Boolean = true,
    )

    data class Deposit(
        /** How long an intent accepts arrivals before it reads as expired. */
        val intentTtl: Duration = Duration.ofMinutes(30),
        /**
         * How far off the promised amount still counts as matched. Needed
         * because the USD value is floored to 4dp at detection and exchanges
         * take their own cut — without it, a cent short reads as an
         * underpayment forever.
         */
        val matchToleranceUsd: BigDecimal = BigDecimal("0.01"),
    )
}
