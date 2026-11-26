package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import javax.sql.DataSource

/**
 * The database remembers which money it has seen (EG-851).
 *
 * The test site's database holds testnet balances, deposit addresses and block
 * cursors. Booting it as MAINNET would make test dollars withdrawable and point
 * the mainnet monitor at a testnet height, so the first boot with a network on
 * writes its mode into the database and every later boot must name the same.
 *
 * The table comes from the migration itself, read off the classpath: Flyway is
 * off in these slices and no entity maps it.
 *
 * NOT_SUPPORTED: the guard's write is what a later boot reads, so it must
 * commit like it does at a real boot.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CryptoNetworkModeGuardTest : PostgresRepositoryTest() {
    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var syncStateRepository: CryptoSyncStateRepository

    private lateinit var jdbc: JdbcTemplate

    @BeforeEach
    fun freshMarker() {
        jdbc = JdbcTemplate(dataSource)
        val migration =
            PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/V*__crypto_network_marker.sql")
                .single()
        jdbc.execute(migration.getContentAsString(Charsets.UTF_8))
        jdbc.update("delete from crypto_network_marker")
        syncStateRepository.deleteAll()
    }

    @AfterEach
    fun noHistoryLeftBehind() {
        syncStateRepository.deleteAll()
    }

    @Test
    fun `a deployment with crypto off boots and leaves no marker`() {
        guard(crypto(mode = null, eth = off)).verify()

        assertThat(marker()).isNull()
    }

    @Test
    fun `the first testnet boot writes TESTNET into the database`() {
        guard(crypto(CryptoNetworkMode.TESTNET)).verify()

        assertThat(marker()).isEqualTo("TESTNET")
    }

    @Test
    fun `a testnet boot on a testnet database boots`() {
        guard(crypto(CryptoNetworkMode.TESTNET)).verify()
        guard(crypto(CryptoNetworkMode.TESTNET)).verify()

        assertThat(marker()).isEqualTo("TESTNET")
    }

    @Test
    fun `a mainnet boot on a database that has seen testnet money is refused`() {
        guard(crypto(CryptoNetworkMode.TESTNET)).verify()

        assertThatThrownBy { guard(crypto(CryptoNetworkMode.MAINNET, eth = ethMainnet)).verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("TESTNET")
            .hasMessageContaining("MAINNET")
        assertThat(marker()).isEqualTo("TESTNET")
    }

    @Test
    fun `a testnet boot on a mainnet database is refused`() {
        guard(crypto(CryptoNetworkMode.MAINNET, eth = ethMainnet)).verify()

        assertThatThrownBy { guard(crypto(CryptoNetworkMode.TESTNET)).verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("MAINNET")
    }

    @Test
    fun `contradicting settings are refused, listed, and write no marker`() {
        val crypto = crypto(CryptoNetworkMode.MAINNET)

        assertThatThrownBy { guard(crypto, testCreditsEnabled = true).verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("ETH_CHAIN_ID")
            .hasMessageContaining("MONEY_TEST_CREDITS_ENABLED")
        assertThat(marker()).isNull()
    }

    @Test
    fun `a wiped mode on a marked database is refused rather than re-marked`() {
        guard(crypto(CryptoNetworkMode.TESTNET)).verify()

        assertThatThrownBy { guard(crypto(mode = null)).verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("CRYPTO_NETWORK_MODE")
        assertThat(marker()).isEqualTo("TESTNET")
    }

    @Test
    fun `a first mainnet mark on a database with chain history from before the mark is refused`() {
        chainHistory()

        assertThatThrownBy { guard(crypto(CryptoNetworkMode.MAINNET, eth = ethMainnet)).verify() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("crypto_sync_state")
        assertThat(marker()).isNull()
    }

    @Test
    fun `a first testnet mark on such a database is allowed, the safe way round`() {
        chainHistory()

        guard(crypto(CryptoNetworkMode.TESTNET)).verify()

        assertThat(marker()).isEqualTo("TESTNET")
    }

    @Test
    fun `a mainnet database keeps booting once it has history of its own`() {
        guard(crypto(CryptoNetworkMode.MAINNET, eth = ethMainnet)).verify()
        chainHistory()

        guard(crypto(CryptoNetworkMode.MAINNET, eth = ethMainnet)).verify()

        assertThat(marker()).isEqualTo("MAINNET")
    }

    @Test
    fun `turning crypto off on a marked database still boots`() {
        guard(crypto(CryptoNetworkMode.TESTNET)).verify()

        guard(crypto(mode = null, eth = off)).verify()

        assertThat(marker()).isEqualTo("TESTNET")
    }

    private fun guard(
        crypto: CryptoProperties,
        testCreditsEnabled: Boolean = false,
    ) = CryptoNetworkModeGuard(jdbc, crypto, testCreditsEnabled)

    /** A block cursor, as a monitor leaves one: the trace of a chain this database has read. */
    private fun chainHistory() {
        syncStateRepository.saveAndFlush(
            CryptoSyncState(network = CryptoNetwork.ETH, lastProcessedBlock = 7_000_000, latestKnownBlock = 7_000_010),
        )
    }

    private fun marker(): String? = jdbc.queryForList("select mode from crypto_network_marker", String::class.java).singleOrNull()

    private companion object {
        val sepolia = CryptoProperties.Network(enabled = true, chainId = 11_155_111)
        val ethMainnet = CryptoProperties.Network(enabled = true, chainId = 1, rpcUrl = "https://ethereum-rpc.publicnode.com", verifyUrl = "https://eth.drpc.org")
        val off = CryptoProperties.Network()

        fun crypto(
            mode: CryptoNetworkMode?,
            eth: CryptoProperties.Network = sepolia,
        ) = CryptoProperties(networkMode = mode, networks = CryptoProperties.Networks(eth = eth))
    }
}
