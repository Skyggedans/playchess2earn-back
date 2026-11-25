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
 * A database that read a chain before the mark existed (V172) carries no mark
 * but may carry that chain's traces: block cursors, deposit addresses,
 * deposits, withdrawals. Whose chain they were is unknown, so such a database
 * takes TESTNET — the safe way round — and never a first MAINNET.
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

        if (mode == CryptoNetworkMode.MAINNET && unmarked()) {
            val traces = CHAIN_HISTORY.filter { hasRows(it) }

            check(traces.isEmpty()) {
                "This database read a chain before it carried a network mark (${traces.joinToString()} have rows), " +
                    "so it cannot be told testnet from mainnet and refuses a first MAINNET mark. Real money starts on a new database"
            }
        }

        val _ = jdbc.update("insert into crypto_network_marker (id, mode) values (1, ?) on conflict (id) do nothing", mode.name)
        val marked = jdbc.queryForObject("select mode from crypto_network_marker where id = 1", String::class.java)

        check(marked == mode.name) {
            "This database has carried $marked money and refuses to boot as $mode. " +
                "A database that has seen one never serves the other: point CRYPTO_NETWORK_MODE back at $marked, or use a new database"
        }

        log.info("Crypto network mode {} matches the database", mode)
    }

    private fun unmarked(): Boolean = jdbc.queryForObject("select count(*) from crypto_network_marker", Long::class.java) == 0L

    private fun hasRows(table: String): Boolean =
        jdbc.queryForObject("select to_regclass(?) is not null", Boolean::class.java, table) == true &&
            jdbc.queryForObject("select exists (select 1 from $table)", Boolean::class.java) == true

    private companion object {
        /** Every table a chain leaves a trace in; constants, never input, so safe to splice into SQL. */
        val CHAIN_HISTORY =
            listOf(
                "crypto_sync_state",
                "crypto_addresses",
                "crypto_deposits",
                "crypto_deposit_intents",
                "crypto_withdrawals",
            )

        private val log = LoggerFactory.getLogger(CryptoNetworkModeGuard::class.java)
    }
}
