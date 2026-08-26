package com.playchess2earn.chess.money

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * The open-escrow query, against the engine that will serve it.
 *
 * `group by` + `having sum(...)` is a shape the mocked repositories in every
 * other money test never resolve into SQL, and its arithmetic is the whole
 * answer: it has to net a reserve against its release and report only the
 * references still under water. A wrong query here shows up as a wallet popover
 * quietly claiming the user is staked in games that finished last week.
 */
class OpenEscrowSqlTest : PostgresRepositoryTest() {
    @Autowired private lateinit var transactions: BalanceTransactionRepository

    @Autowired private lateinit var users: UserRepository

    private lateinit var alice: User
    private lateinit var bob: User

    private val escrowTypes = listOf(BalanceTxType.GAME_RESERVE, BalanceTxType.GAME_RESERVE_RELEASE)

    @BeforeEach
    fun setUp() {
        transactions.deleteAll()

        alice = users.save(User(email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER)))
    }

    private fun row(
        user: User,
        type: BalanceTxType,
        amount: String,
        referenceType: String? = "LobbyGame",
        referenceId: String? = "lobby-1",
    ) = transactions.save(
        BalanceTransaction(
            user = user,
            type = type,
            amount = BigDecimal(amount),
            balanceAfter = BigDecimal("0"),
            referenceType = referenceType,
            referenceId = referenceId,
        ),
    )

    private fun openFor(user: User) = transactions.findOpenEscrowReferences(user.id!!, escrowTypes)

    @Test
    fun `a stake with no release is still held`() {
        row(alice, BalanceTxType.GAME_RESERVE, "-10.00")

        assertThat(openFor(alice)).containsExactly("lobby-1")
    }

    @Test
    fun `a released stake is not held any more`() {
        row(alice, BalanceTxType.GAME_RESERVE, "-10.00")
        row(alice, BalanceTxType.GAME_RESERVE_RELEASE, "10.00")

        assertThat(openFor(alice)).isEmpty()
    }

    @Test
    fun `two references count once each, not once per row`() {
        // Additive reserves against one lobby are one stake, not two.
        row(alice, BalanceTxType.GAME_RESERVE, "-10.00")
        row(alice, BalanceTxType.GAME_RESERVE, "-5.00")
        row(alice, BalanceTxType.GAME_RESERVE, "-25.00", referenceType = "Tournament", referenceId = "t-9")

        assertThat(openFor(alice)).containsExactlyInAnyOrder("lobby-1", "t-9")
    }

    @Test
    fun `the same reference id under a different type is its own stake`() {
        // Reference ids are only unique within their type — a puzzle session and
        // a lobby game can both be "1".
        row(alice, BalanceTxType.GAME_RESERVE, "-10.00", referenceType = "LobbyGame", referenceId = "1")
        row(alice, BalanceTxType.GAME_RESERVE, "-10.00", referenceType = "PuzzleSession", referenceId = "1")

        assertThat(openFor(alice)).hasSize(2)
    }

    @Test
    fun `one player's escrow is never another's`() {
        row(bob, BalanceTxType.GAME_RESERVE, "-10.00")

        assertThat(openFor(alice)).isEmpty()
        assertThat(openFor(bob)).containsExactly("lobby-1")
    }

    @Test
    fun `a movement with no reference is not a stake`() {
        row(alice, BalanceTxType.GAME_RESERVE, "-10.00", referenceType = null, referenceId = null)

        assertThat(openFor(alice)).isEmpty()
    }
}
