package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.session.AuthSession
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import java.util.UUID

/**
 * What the collusion module stores verbatim, against Postgres (EG-500).
 *
 * The session fingerprint is `ip|user-agent`, read straight off auth_sessions,
 * and a session now keeps up to 1024 characters of its User-Agent. At the
 * varchar(255) an unqualified String gets, one pair of accounts behind an
 * in-app browser failed the whole graph rebuild — every edge, address and
 * cluster — and the scheduler turned that into one warning line every six
 * hours. An admin's note on an address or on a dismissed finding had the same
 * ceiling, and a longer one was refused with a 409.
 */
class CollusionTextRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sources: AccountLinkSourceRepository

    @Autowired private lateinit var links: AccountLinkRepository

    @Autowired private lateinit var addresses: CollusionAddressRepository

    @Autowired private lateinit var clusters: AccountLinkClusterRepository

    @Autowired private lateinit var members: AccountLinkClusterMemberRepository

    @Autowired private lateinit var infrastructure: AccountLinkInfrastructureRepository

    @Autowired private lateinit var findings: CollusionFindingRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var entityManager: EntityManager

    private fun user(nickname: String) =
        users.save(User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER)))

    private fun reload() {
        entityManager.flush()
        entityManager.clear()
    }

    @Test
    fun `two accounts behind one browser with a long User-Agent are linked`() {
        val userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) [FBAN/FBIOS;FBAV/466.0.0.39.107] ".padEnd(1024, 'x')
        val alice = user("alice")
        val bob = user("bob")

        for (owner in listOf(alice, bob)) {
            entityManager.persist(
                AuthSession(id = UUID.randomUUID(), userId = owner.id!!, userAgent = userAgent, ipAddress = "203.0.113.7"),
            )
        }

        reload()

        AccountLinkGraphService(
            sourceRepository = sources,
            linkRepository = links,
            addressRepository = addresses,
            clusterRepository = clusters,
            memberRepository = members,
            infrastructureRepository = infrastructure,
            properties = CollusionProperties(),
            antiCheat = AntiCheatProperties(),
            transactionManager = transactionManager,
        ).rebuild()

        reload()

        assertThat(links.findBySourceAndDetailValue(AccountLinkSource.SESSION_IP_UA, "203.0.113.7|$userAgent"))
            .singleElement()
            .satisfies({ assertThat(setOf(it.userAId, it.userBId)).isEqualTo(setOf(alice.id, bob.id)) })
    }

    @Test
    fun `an admin's notes are kept whole`() {
        val note =
            (
                "Payment processor's hot wallet: thousands of unrelated customers withdraw to it, " +
                    "so sharing it says nothing about who controls an account. "
            ).repeat(10)

        val address =
            addresses.save(
                CollusionAddress(
                    network = CryptoNetwork.ETH,
                    kind = CollusionAddressKind.WITHDRAWAL_TO,
                    address =
                        "0x" + "a".repeat(40),
                    note = note,
                ),
            )
        val finding = findings.save(CollusionFinding(type = CollusionFindingType.WIN_TRADING_PAIR, reviewNote = note))

        reload()

        assertThat(addresses.findById(address.id!!).get().note).isEqualTo(note).hasSizeGreaterThan(255)
        assertThat(findings.findById(finding.id!!).get().reviewNote).isEqualTo(note)
    }
}
