package com.playchess2earn.chess.crypto

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.InitializingBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/**
 * Refuses to boot a database as the other money (EG-851).
 *
 * The test site and the real site never share a database: deposit addresses,
 * the monitors' block cursors and the one `USD` ledger carry no test/real mark
 * of their own. So the database carries one. The first boot with a network on
 * writes [CryptoProperties.networkMode] into `crypto_network_marker`, and any
 * later boot that names the other mode, names none, or contradicts its own
 * chain settings ([CryptoNetworkModeCheck]) stops here. Turning a testnet
 * database into a mainnet one takes a new database, never an `.env` edit.
 *
 * Runs while the context refreshes, before any `@Scheduled` monitor or sweeper
 * has had a tick. Replicas booting together race only on an
 * `insert … on conflict do nothing`, and then all read the same row.
 */
@Component
class CryptoNetworkModeGuard(
    private val jdbc: JdbcTemplate,
    private val crypto: CryptoProperties,
    @Value("\${money.test-credits-enabled:false}") private val testCreditsEnabled: Boolean,
) : InitializingBean {
    override fun afterPropertiesSet() = verify()

    fun verify() {
        val violations = CryptoNetworkModeCheck.violations(crypto, testCreditsEnabled)

        check(violations.isEmpty()) { "Crypto network settings refused: ${violations.joinToString("; ")}" }

        val mode = crypto.networkMode

        if (!crypto.anyNetworkEnabled() || mode == null) return

        val _ = jdbc.update("insert into crypto_network_marker (id, mode) values (1, ?) on conflict (id) do nothing", mode.name)
        val marked = jdbc.queryForObject("select mode from crypto_network_marker where id = 1", String::class.java)

        check(marked == mode.name) {
            "This database has carried $marked money and refuses to boot as $mode. " +
                "A database that has seen one never serves the other: point CRYPTO_NETWORK_MODE back at $marked, or use a new database"
        }

        log.info("Crypto network mode {} matches the database", mode)
    }

    private companion object {
        private val log = LoggerFactory.getLogger(CryptoNetworkModeGuard::class.java)
    }
}
