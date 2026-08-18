package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * `payoutAddresses` is the whole security boundary of auto-withdrawal, and the
 * COMPLETED filter that makes it a boundary is enforced only by this derived
 * query's name. Every other test touching it stubs [CryptoWithdrawalRepository]
 * on a mock, so the query itself has never run — a well-formed but wrong name
 * (e.g. `findAllByUserIdAndStatusNot`) would pass Spring Data's bootstrap
 * validation and silently change who an auto-withdrawal can pay out to.
 */
class CryptoAutoWithdrawalRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var withdrawals: CryptoWithdrawalRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var owner: User
    private lateinit var other: User

    @BeforeEach
    fun setUp() {
        owner = users.save(user("owner"))
        other = users.save(user("other"))
    }

    @Test
    fun `only the owner's completed withdrawal is whitelisted`() {
        // Every status the enum defines, so a future value has to be taught to
        // this test instead of silently joining the whitelist.
        CryptoWithdrawalStatus.entries.forEach { status ->
            withdrawals.saveAndFlush(withdrawal(owner, status, "owner-${status.name}"))
        }
        withdrawals.saveAndFlush(withdrawal(other, CryptoWithdrawalStatus.COMPLETED, "other-completed"))
        entityManager.clear()

        val whitelisted = withdrawals.findAllByUserIdAndStatus(owner.id!!, CryptoWithdrawalStatus.COMPLETED)

        assertThat(whitelisted)
            .extracting<String> { it.toAddress }
            .containsExactly("owner-COMPLETED")
    }

    private fun withdrawal(
        user: User,
        status: CryptoWithdrawalStatus,
        toAddress: String,
    ) = CryptoWithdrawal(
        user = user,
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        toAddress = toAddress,
        amount = BigDecimal("100"),
        amountUsd = BigDecimal("100"),
        feeUsd = BigDecimal("1"),
        totalChargeUsd = BigDecimal("100"),
        netAmount = BigDecimal("99"),
        status = status,
    )

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )
}
