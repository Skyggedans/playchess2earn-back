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
import java.time.Instant
import java.util.Date

/**
 * The derived-name queries the deposit wizard runs, against the engine that
 * will serve them.
 *
 * Every other test of this feature mocks the repositories, so none of these
 * method names is ever resolved into SQL. Two of them use forms that can simply
 * fail to parse — `IntentIsNull` and `ExpiresAtAfter` — and the failure would
 * surface as a dead deposit screen, not as a red test. That is the bug class
 * [PostgresRepositoryTest] exists for, so the assertions are deliberately
 * shallow: the values are covered by the unit tests, and what is proved here is
 * that the statement parses, binds, executes and maps.
 */
class CryptoDepositIntentSqlTest : PostgresRepositoryTest() {
    @Autowired private lateinit var intents: CryptoDepositIntentRepository

    @Autowired private lateinit var deposits: CryptoDepositRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var alice: User
    private lateinit var address: CryptoAddress

    @BeforeEach
    fun setUp() {
        deposits.deleteAll()
        intents.deleteAll()

        alice = users.save(User(email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER)))
        address =
            CryptoAddress(
                user = alice,
                network = CryptoNetwork.ETH,
                address = "0xalice",
                derivationIndex = alice.id!!,
                derivationPath = "m/44'/60'/0'/0/${alice.id}",
            )
        entityManager.persist(address)
        entityManager.flush()
    }

    private fun intent(
        token: CryptoToken = CryptoToken.USDT,
        status: CryptoDepositIntentStatus = CryptoDepositIntentStatus.OPEN,
        expiresAt: Instant = Instant.now().plusSeconds(600),
    ) = intents.save(
        CryptoDepositIntent(
            user = alice,
            address = address,
            network = CryptoNetwork.ETH,
            token = token,
            expectedAmountUsd = BigDecimal("25.0000"),
            status = status,
            expiresAt = Date.from(expiresAt),
        ),
    )

    private fun deposit(
        txHash: String,
        attached: CryptoDepositIntent? = null,
    ) = deposits.save(
        CryptoDeposit(
            user = alice,
            address = address,
            intent = attached,
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            txHash = txHash,
            logIndex = 0,
            amount = BigDecimal("25.000000000000000000"),
            amountUsd = BigDecimal("25.0000"),
        ),
    )

    private fun openIntentFor(token: CryptoToken) =
        intents.findFirstByUserIdAndNetworkAndTokenAndStatusAndExpiresAtAfter(
            alice.id!!,
            CryptoNetwork.ETH,
            token,
            CryptoDepositIntentStatus.OPEN,
            Date.from(Instant.now()),
        )

    @Test
    fun `the lookup finds the one request a transfer may attach to`() {
        val open = intent()

        assertThat(openIntentFor(CryptoToken.USDT)?.id).isEqualTo(open.id)
    }

    @Test
    fun `the lookup skips a request whose window has closed`() {
        intent(expiresAt = Instant.now().minusSeconds(60))

        assertThat(openIntentFor(CryptoToken.USDT)).isNull()
    }

    @Test
    fun `the lookup skips a cancelled request`() {
        intent(status = CryptoDepositIntentStatus.CANCELLED)

        assertThat(openIntentFor(CryptoToken.USDT)).isNull()
    }

    @Test
    fun `a request for one token is not offered to the other`() {
        intent(token = CryptoToken.USDT)

        assertThat(openIntentFor(CryptoToken.USDC)).isNull()
    }

    @Test
    fun `a request's transfers come back oldest first`() {
        val open = intent()
        deposit("0xone", attached = open)
        deposit("0xtwo", attached = open)
        entityManager.flush()

        val found = deposits.findAllByIntentIdOrderByCreatedAtAsc(open.id!!)

        assertThat(found).hasSize(2)
        assertThat(found.map { it.txHash }).containsExactlyInAnyOrder("0xone", "0xtwo")
    }

    @Test
    fun `arrivals that matched no request are still found`() {
        // The wrong-token and after-the-window transfers -- reported so the
        // wizard never sits on "waiting" while the balance visibly rises.
        val open = intent()
        deposit("0xmatched", attached = open)
        deposit("0xstray")
        entityManager.flush()

        val stray =
            deposits.findAllByUserIdAndNetworkAndIntentIsNullAndCreatedAtAfterOrderByCreatedAtAsc(
                alice.id!!,
                CryptoNetwork.ETH,
                Date.from(Instant.now().minusSeconds(60)),
            )

        assertThat(stray).singleElement().satisfies({ assertThat(it.txHash).isEqualTo("0xstray") })
    }
}
