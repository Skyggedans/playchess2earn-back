package com.playchess2earn.chess.money

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

/**
 * How many stakes a user's escrow is spread across — the number the wallet
 * popover prints beside the escrowed amount.
 *
 * The arithmetic lives in the query (proved against Postgres in
 * [OpenEscrowSqlTest]); what is worth pinning here is which transaction types
 * the service hands it. Include a settlement type by accident and every
 * finished game reads as live.
 */
class MoneyServiceEscrowCountTest {
    private val userBalanceRepository = mock(UserBalanceRepository::class.java)
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)

    private val service = MoneyService(userBalanceRepository, balanceTransactionRepository, MoneyProperties(enforce = true))

    private val user = User(id = 7L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    /** The exact pair the service is expected to ask with — nothing that settles. */
    private val escrowTypes = listOf(BalanceTxType.GAME_RESERVE, BalanceTxType.GAME_RESERVE_RELEASE)

    @Test
    fun `it counts one open stake per reference the ledger still holds`() {
        given(balanceTransactionRepository.findOpenEscrowReferences(7L, escrowTypes))
            .willReturn(listOf("lobby-1", "tournament-9"))

        assertThat(service.openEscrowCount(user)).isEqualTo(2)
    }

    @Test
    fun `a user holding nothing is not counted as holding one`() {
        given(balanceTransactionRepository.findOpenEscrowReferences(7L, escrowTypes)).willReturn(emptyList())

        assertThat(service.openEscrowCount(user)).isZero()
    }

    @Test
    fun `only the two escrow movements are asked for, never a settlement`() {
        // The stub above answers only for this exact pair; the verify says so
        // out loud, because a widened type list would still return a number and
        // simply return the wrong one.
        given(balanceTransactionRepository.findOpenEscrowReferences(7L, escrowTypes)).willReturn(emptyList())

        service.openEscrowCount(user)

        verify(balanceTransactionRepository).findOpenEscrowReferences(7L, escrowTypes)
    }
}
