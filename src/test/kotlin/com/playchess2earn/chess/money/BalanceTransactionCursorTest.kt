package com.playchess2earn.chess.money

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal
import java.util.Date

/**
 * The activity feed's ledger page, against a real Postgres.
 *
 * The first page is the one every caller asks for, and it used to be built by
 * passing `Date(Long.MAX_VALUE)` as "no cursor" — year 292278994, which
 * Postgres rejects with "timestamp out of range". Every `/user/{id}/activity`
 * answered 409. Nothing in memory could see it; only a real database can.
 */
class BalanceTransactionCursorTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var balanceTransactionRepository: BalanceTransactionRepository

    @Autowired
    private lateinit var userRepository: UserRepository

    private fun user() =
        userRepository.saveAndFlush(
            User(email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER)),
        )

    private fun row(user: User, amount: String) =
        balanceTransactionRepository.saveAndFlush(
            BalanceTransaction(
                user = user,
                type = BalanceTxType.GAME_WIN,
                amount = BigDecimal(amount),
                balanceAfter = BigDecimal(amount),
            ),
        )

    @Test
    fun `a null cursor reads the newest page rather than blowing up`() {
        val subject = user()

        row(subject, "5.00")

        val page =
            balanceTransactionRepository.findByTypeNewest(
                userId = subject.id!!,
                types = listOf(BalanceTxType.GAME_WIN),
                pageable = PageRequest.of(0, 20),
            )

        assertThat(page).hasSize(1)
    }

    @Test
    fun `a cursor still excludes what is at or past it`() {
        val subject = user()

        row(subject, "5.00")

        Thread.sleep(5)

        val cursor = Date()

        Thread.sleep(5)

        row(subject, "7.00")

        val page =
            balanceTransactionRepository.findByTypeBefore(
                userId = subject.id!!,
                types = listOf(BalanceTxType.GAME_WIN),
                before = cursor,
                pageable = PageRequest.of(0, 20),
            )

        assertThat(page.map { it.amount.toPlainString() }).containsExactly("5.00")
    }
}
