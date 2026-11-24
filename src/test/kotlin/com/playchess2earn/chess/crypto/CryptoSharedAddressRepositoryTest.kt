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
 * One wallet address paid out to from two accounts is a cheap sign of one
 * person behind both (EG-844). A flag for a reviewer, never a block: an
 * exchange's address can be shared by strangers.
 */
class CryptoSharedAddressRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var withdrawals: CryptoWithdrawalRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var alice: User
    private lateinit var bob: User
    private lateinit var carol: User

    @BeforeEach
    fun setUp() {
        alice = users.save(user("alice"))
        bob = users.save(user("bob"))
        carol = users.save(user("carol"))
    }

    @Test
    fun `an address two accounts withdrew to is flagged with both, whatever its case`() {
        withdrawals.saveAndFlush(withdrawal(alice, "0xAbC"))
        withdrawals.saveAndFlush(withdrawal(bob, "0xabc"))
        withdrawals.saveAndFlush(withdrawal(alice, "0xabc"))
        withdrawals.saveAndFlush(withdrawal(carol, "0xcarol-only"))
        entityManager.clear()

        val shared = withdrawals.findSharedAddresses()

        assertThat(shared).singleElement().satisfies({
            assertThat(it.address).isEqualTo("0xabc")
            assertThat(it.userIds.split(',').map(String::toLong)).containsExactlyInAnyOrder(alice.id, bob.id)
        })
        assertThat(withdrawals.countSharedAddresses()).isEqualTo(1L)
    }

    @Test
    fun `one account using one address many times is not a flag`() {
        withdrawals.saveAndFlush(withdrawal(alice, "0xa"))
        withdrawals.saveAndFlush(withdrawal(alice, "0xa"))
        entityManager.clear()

        assertThat(withdrawals.findSharedAddresses()).isEmpty()
        assertThat(withdrawals.countSharedAddresses()).isZero()
    }

    private fun withdrawal(
        user: User,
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
        status = CryptoWithdrawalStatus.COMPLETED,
    )

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )
}
