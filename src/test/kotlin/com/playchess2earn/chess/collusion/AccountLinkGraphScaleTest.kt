package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import com.playchess2earn.chess.crypto.CryptoWithdrawal
import com.playchess2earn.chess.session.AuthSession
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.springframework.aop.framework.ProxyFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.interceptor.TransactionInterceptor
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Duration
import java.util.UUID
import javax.sql.DataSource

/**
 * The account-link graph at the size of a shared network address (EG-543).
 *
 * Everybody behind one NAT — an office, a campus, a carrier's CGNAT — signs in
 * from the same IP. The session sources had no degree cap, so N such accounts
 * made N(N−1)/2 edges per source. Each edge was a find-then-save that made
 * Hibernate dirty-check the whole growing persistence context first, and all of
 * it ran in one transaction. On the EG-503 stand 1194 accounts on the gateway's
 * address kept the scan going for 937 s and more, holding a sched-* thread and
 * a database connection the whole time.
 *
 * Against Postgres, through a real transactional proxy, so the service's
 * transactions begin and commit as they do under the scheduler. The rows are
 * removed after each test.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AccountLinkGraphScaleTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var sources: AccountLinkSourceRepository

    @Autowired private lateinit var links: AccountLinkRepository

    @Autowired private lateinit var addresses: CollusionAddressRepository

    @Autowired private lateinit var clusters: AccountLinkClusterRepository

    @Autowired private lateinit var members: AccountLinkClusterMemberRepository

    @Autowired private lateinit var infrastructure: AccountLinkInfrastructureRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val tag = UUID.randomUUID().toString().take(6)

    private val people = mutableListOf<User>()

    @AfterEach
    fun tearDown() {
        // A scan that ran past its timeout goes on in its own thread and its own
        // transaction, and holds the JVM open for minutes: end its connection.
        jdbc.queryForList(
            "select pg_terminate_backend(pid) from pg_stat_activity where datname = current_database() " +
                "and pid <> pg_backend_pid() and xact_start < clock_timestamp() - interval '5 seconds'",
        )

        // The graph's own tables hold nothing but what these scans wrote: every
        // other test that touches them rolls its transaction back.
        listOf(
            "account_link_cluster_members",
            "account_link_clusters",
            "account_links",
            "account_link_infrastructure",
            "collusion_addresses",
        ).forEach { jdbc.update("delete from $it") }

        people.forEach {
            jdbc.update("delete from crypto_withdrawals where user_id = ?", it.id)
            jdbc.update("delete from auth_sessions where user_id = ?", it.id)
        }

        users.deleteAll(people)
    }

    @Test
    fun `three hundred accounts behind one address write no pair for it, and the scan takes seconds`() {
        signIn(accounts(300), ip = NAT, browser = { CHROME })

        // Before EG-543 this was 44 850 pairs per source, each written after a
        // dirty check of every pair written before it: minutes, not seconds.
        assertTimeoutPreemptively(Duration.ofSeconds(10)) { graph().rebuild() }

        assertThat(rows(AccountLinkSource.SESSION_IP, NAT)).isZero()
        assertThat(rows(AccountLinkSource.SESSION_IP_UA, "$NAT|$CHROME")).isZero()
        assertThat(infrastructure.findAll().map { Triple(it.source, it.detailValue, it.degree) })
            .containsExactlyInAnyOrder(
                Triple(AccountLinkSource.SESSION_IP, NAT, 300),
                Triple(AccountLinkSource.SESSION_IP_UA, "$NAT|$CHROME", 300),
            )
    }

    @Test
    fun `an address that crosses the cap between two scans takes its old pairs down with it`() {
        signIn(accounts(10), ip = CAFE)
        graph().rebuild()

        // Ten accounts is still the cap, not over it.
        assertThat(liveRows(AccountLinkSource.SESSION_IP, CAFE)).isEqualTo(45)

        signIn(accounts(1), ip = CAFE)
        graph().rebuild()

        // The eleventh: what the first scan wrote is suppressed, and nothing is
        // added for the newcomer.
        assertThat(liveRows(AccountLinkSource.SESSION_IP, CAFE)).isZero()
        assertThat(rows(AccountLinkSource.SESSION_IP, CAFE)).isEqualTo(45)
        assertThat(infrastructure.findAll().map { Triple(it.source, it.detailValue, it.degree) })
            .containsExactly(Triple(AccountLinkSource.SESSION_IP, CAFE, 11))
    }

    @Test
    fun `an address and browser shared by a sixth account is infrastructure`() {
        val office = accounts(6)

        signIn(office.take(5), ip = CAFE, browser = { CHROME })
        graph().rebuild()

        assertThat(liveRows(AccountLinkSource.SESSION_IP_UA, "$CAFE|$CHROME")).isEqualTo(10)

        signIn(office.drop(5), ip = CAFE, browser = { CHROME })
        graph().rebuild()

        assertThat(liveRows(AccountLinkSource.SESSION_IP_UA, "$CAFE|$CHROME")).isZero()
        assertThat(infrastructure.findAll().map { Triple(it.source, it.detailValue, it.degree) })
            .containsExactly(Triple(AccountLinkSource.SESSION_IP_UA, "$CAFE|$CHROME", 6))
    }

    @Test
    fun `an address back under the cap is linked again and loses its mark`() {
        val crowd = accounts(12)

        signIn(crowd, ip = CAFE)
        graph().rebuild()

        crowd.drop(6).forEach { jdbc.update("delete from auth_sessions where user_id = ?", it.id) }
        graph().rebuild()

        assertThat(liveRows(AccountLinkSource.SESSION_IP, CAFE)).isEqualTo(15)
        assertThat(rows(AccountLinkSource.SESSION_IP, CAFE)).isEqualTo(15)
        assertThat(infrastructure.findAll()).isEmpty()
    }

    @Test
    fun `a shared payout address and a small shared address still make one cluster`() {
        val (x, y) = aLinkedPair()

        assertThat(graph().rebuild()).isEqualTo(1)

        val cluster = clusters.findAll().single()

        assertThat(cluster.status).isEqualTo(AccountLinkClusterStatus.ACTIVE)
        // The payout address and the shared address by noisy-OR: 1 − 0.20 × 0.85.
        assertThat(cluster.topWeight).isCloseTo(0.83, within(1e-9))
        assertThat(members.findAllByClusterId(cluster.id!!).map { it.userId })
            .containsExactlyInAnyOrder(x.id!!, y.id!!)
        // The address alone links nobody, and its pairs are kept all the same:
        // a finding's link weight and the admin's dossier read them.
        assertThat(liveRows(AccountLinkSource.WITHDRAWAL_TO_ADDRESS, PAYOUT)).isEqualTo(1)
        assertThat(liveRows(AccountLinkSource.SESSION_IP, HOME)).isEqualTo(3)
    }

    @Test
    fun `a second scan over the same accounts changes nothing`() {
        aLinkedPair()

        val service = graph()

        assertThat(service.rebuild()).isEqualTo(1)

        val edges = edgeRows()
        val clusterRows = clusters.findAll().map { it.id to it.clusterKey }

        assertThat(service.rebuild()).isEqualTo(1)

        assertThat(edgeRows()).isEqualTo(edges)
        assertThat(clusters.findAll().map { it.id to it.clusterKey }).isEqualTo(clusterRows)
    }

    @Test
    fun `the graph is written in transactions of its own, never one for the whole scan`() {
        // Six shared values, two to a transaction: one payout address and five
        // households, each of two accounts on an address of its own.
        val (x, y) = accounts(2)

        withdraw(x, PAYOUT)
        withdraw(y, PAYOUT)
        (1..5).forEach { signIn(accounts(2), ip = "192.0.2.$it") }

        assertThat(graph(LinkProperties(writeBatch = 2)).rebuild()).isEqualTo(1)

        // xmin is the transaction that inserted the row.
        val edgeTransactions = jdbc.queryForList("select distinct xmin::text from account_links", String::class.java)
        val clusterTransactions =
            jdbc.queryForList("select distinct xmin::text from account_link_clusters", String::class.java)

        assertThat(edgeTransactions).hasSize(3)
        assertThat(clusterTransactions).singleElement().isNotIn(edgeTransactions)
    }

    // ---------------------------------------------------------------- fixtures

    /** Two accounts paid out to one address, signed in from one address with a third. */
    private fun aLinkedPair(): List<User> {
        val (x, y, z) = accounts(3)

        withdraw(x, PAYOUT)
        withdraw(y, PAYOUT)
        signIn(listOf(x, y, z), ip = HOME)

        return listOf(x, y)
    }

    private fun accounts(count: Int): List<User> =
        users
            .saveAll(
                (1..count).map {
                    val nickname = "eg543-$tag-${people.size + it}"

                    User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))
                },
            ).also { people += it }

    /** Each account on its own browser unless told otherwise, so only the address is shared. */
    private fun signIn(
        accounts: List<User>,
        ip: String,
        browser: (User) -> String = { "Browser of ${it.nickname}" },
    ) = inTransaction {
        accounts.forEach {
            entityManager.persist(
                AuthSession(id = UUID.randomUUID(), userId = it.id!!, userAgent = browser(it), ipAddress = ip),
            )
        }
    }

    private fun withdraw(
        account: User,
        to: String,
    ) = inTransaction {
        entityManager.persist(
            CryptoWithdrawal(
                user = account,
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = to,
                amount = BigDecimal.ONE,
                amountUsd = BigDecimal.ONE,
                feeUsd = BigDecimal.ZERO,
                totalChargeUsd = BigDecimal.ONE,
                netAmount = BigDecimal.ONE,
            ),
        )
    }

    private fun inTransaction(block: () -> Unit) = TransactionTemplate(transactionManager).executeWithoutResult { block() }

    private fun rows(
        source: AccountLinkSource,
        value: String,
    ): Int =
        jdbc.queryForObject(
            "select count(*) from account_links where source = ? and detail_value = ?",
            Int::class.java,
            source.name,
            value,
        )!!

    private fun liveRows(
        source: AccountLinkSource,
        value: String,
    ): Int =
        jdbc.queryForObject(
            "select count(*) from account_links where source = ? and detail_value = ? and not suppressed",
            Int::class.java,
            source.name,
            value,
        )!!

    private fun edgeRows() =
        jdbc.queryForList(
            """
            select id, user_a_id, user_b_id, source, detail_value, weight, detail_degree, suppressed, first_seen_at
            from account_links
            order by id
            """,
        )

    private fun graph(link: LinkProperties = LinkProperties()): AccountLinkGraphService =
        transactional(
            AccountLinkGraphService(
                sourceRepository = sources,
                linkRepository = links,
                addressRepository = addresses,
                clusterRepository = clusters,
                memberRepository = members,
                infrastructureRepository = infrastructure,
                properties = CollusionProperties(link = link),
                antiCheat = AntiCheatProperties(),
                transactionManager = transactionManager,
            ),
        )

    private fun <T : Any> transactional(target: T): T =
        ProxyFactory(target)
            .apply {
                isProxyTargetClass = true
                addAdvice(TransactionInterceptor(transactionManager, AnnotationTransactionAttributeSource()))
            }.proxy as T

    private companion object {
        const val NAT = "203.0.113.1"
        const val CAFE = "198.51.100.7"
        const val HOME = "198.51.100.20"
        const val CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/129.0 Safari/537.36"

        /** Already in the normalised form, so it is also the edge's detail value. */
        val PAYOUT = "0x" + "ab".repeat(20)
    }
}
