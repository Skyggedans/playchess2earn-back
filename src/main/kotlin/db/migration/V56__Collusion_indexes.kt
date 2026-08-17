package db.migration

import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context
import java.sql.Connection

/**
 * Indexes for collusion detection: pair enumeration, the money graph, and the
 * account-link graph. Every one of those queries is a sequential scan without
 * them.
 *
 * The gap is systemic rather than accidental: `games` and `lobby` carry no
 * `@Table(indexes = ...)` at all, so everything on them comes from ddl-auto, and
 * Postgres does not auto-index foreign keys. `lobby` has three real FKs to
 * `users` and not one index on any of them.
 *
 * ## Why this is Kotlin and not SQL
 *
 * It was SQL, and it was a deploy-time outage waiting to happen. A plain
 * `CREATE INDEX` takes an ACCESS EXCLUSIVE lock on the table for the whole
 * build, which blocks reads *and* writes — and Flyway runs before the
 * application serves traffic, so twelve indexes over `lobby`, `game_rounds`,
 * `balance_transactions`, the two crypto tables and `auth_sessions` is a
 * startup that stalls for as long as the largest table takes. On an empty
 * database that is milliseconds. On a live one it is the deploy window.
 *
 * `CREATE INDEX CONCURRENTLY` takes only a SHARE UPDATE EXCLUSIVE lock, so
 * ordinary traffic keeps running. It costs a second table pass and it **cannot
 * run inside a transaction** — which is the whole reason this is a Java
 * migration: [canExecuteInTransaction] returning false is the only way to tell
 * Flyway that, and a `DO $$ … $$` block (which is how the SQL version guarded
 * for missing tables) is itself a transaction context, so the guard and the
 * concurrency could not coexist in one script.
 *
 * ## The guard, and what it does not do
 *
 * Each index is skipped when its table is absent, because on a fresh database
 * Flyway runs *before* Hibernate creates anything — the same reason every other
 * migration here is written defensively. Note the honest consequence, unchanged
 * from the SQL version: on a genuinely fresh database these indexes are not
 * created at all, since the tables do not exist yet and Flyway will never
 * revisit an applied migration. They matter on a populated database, which is
 * exactly where the tables are already there.
 *
 * ## Invalid indexes
 *
 * A concurrent build that fails partway — a deadlock, a conflicting DDL, a
 * cancelled statement — leaves the index behind marked `indisvalid = false`.
 * Postgres will not use it, and `IF NOT EXISTS` will not replace it, so without
 * the check below a single failed deploy would leave a permanently dead index
 * that nothing ever notices. Each one is therefore dropped before it is rebuilt.
 *
 * ## If a database already ran the SQL version
 *
 * Only local branches can have: this never reached a deployed environment. But
 * Flyway records a Java migration with a null checksum and type JDBC, so a
 * database that applied the old SQL V56 will fail validation on startup. One
 * `flyway repair` fixes it, and the indexes it already built are picked up by
 * `IF NOT EXISTS` rather than rebuilt.
 */
@Suppress("ClassName")
class V56__Collusion_indexes : BaseJavaMigration() {
    /**
     * `CREATE INDEX CONCURRENTLY` is rejected outright inside a transaction
     * block. This is the entire reason the migration is not a .sql file.
     */
    override fun canExecuteInTransaction(): Boolean = false

    override fun migrate(context: Context) {
        val connection = context.connection

        INDEXES.forEach { index ->
            if (!tableExists(connection, index.table)) return@forEach

            dropIfInvalid(connection, index.name)

            connection.createStatement().use { it.execute(index.ddl) }
        }
    }

    private fun tableExists(
        connection: Connection,
        table: String,
    ): Boolean =
        connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL").use { statement ->
            statement.setString(1, "public.$table")
            statement.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
        }

    /**
     * Removes a leftover from a concurrent build that did not finish.
     *
     * Dropped concurrently too — a plain `DROP INDEX` would take the exclusive
     * lock this migration exists to avoid.
     */
    private fun dropIfInvalid(
        connection: Connection,
        name: String,
    ) {
        val invalid =
            connection
                .prepareStatement(
                    """
                    SELECT true
                    FROM pg_index i
                    JOIN pg_class c ON c.oid = i.indexrelid
                    WHERE c.relname = ? AND NOT i.indisvalid
                    """.trimIndent(),
                ).use { statement ->
                    statement.setString(1, name)
                    statement.executeQuery().use { rows -> rows.next() }
                }

        if (!invalid) return

        connection.createStatement().use { it.execute("DROP INDEX CONCURRENTLY IF EXISTS $name") }
    }

    private data class Index(
        val table: String,
        val name: String,
        val ddl: String,
    )

    private companion object {
        /**
         * Order matters only for readability; each statement is independent and
         * commits on its own, so a failure part-way leaves the earlier indexes
         * in place and the migration is safe to re-run.
         */
        private val INDEXES =
            listOf(
                // The pair enumeration joins game_rounds -> lobby and groups on the
                // two player columns; the per-pair challenge cap filters on both.
                Index(
                    "lobby",
                    "idx_lobby_white_player",
                    "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_lobby_white_player ON lobby (white_player_id)",
                ),
                Index(
                    "lobby",
                    "idx_lobby_black_player",
                    "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_lobby_black_player ON lobby (black_player_id)",
                ),
                Index(
                    "lobby",
                    "idx_lobby_creator",
                    "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_lobby_creator ON lobby (creator_id)",
                ),
                // Partial: only staked games are ever asked about, and they are the
                // minority, so the index stays a fraction of the table's size.
                Index(
                    "lobby",
                    "idx_lobby_pair_staked",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_lobby_pair_staked
                        ON lobby (white_player_id, black_player_id, created_at)
                        WHERE bet > 0
                    """.trimIndent(),
                ),
                // V52 indexed ended_at alone; the detector always pairs it with
                // status, because a round is only a board once it concluded for a
                // real reason.
                Index(
                    "game_rounds",
                    "idx_game_rounds_ended_status",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_game_rounds_ended_status
                        ON game_rounds (ended_at, status)
                    """.trimIndent(),
                ),
                // The existing (reference_type, reference_id) index cannot answer
                // "every settlement since X" — nothing indexes `type` at all.
                Index(
                    "balance_transactions",
                    "idx_balance_transactions_type_created",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_balance_transactions_type_created
                        ON balance_transactions (type, created_at)
                    """.trimIndent(),
                ),
                // Address indexes serve the lifetime-degree grouping and the admin
                // lookup "who else used this address". They deliberately do NOT
                // serve the scan itself: TRX addresses arrive Base58 on the
                // withdrawal side and 41-hex on the deposit side, and Base58 cannot
                // be decoded in SQL, so normalisation happens in Kotlin. lower() is
                // IMMUTABLE, so the expression index is legal; it is exact for ETH
                // and a no-op for TRX hex, which is already lowercase.
                Index(
                    "crypto_deposits",
                    "idx_crypto_deposits_from_addr_lower",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_crypto_deposits_from_addr_lower
                        ON crypto_deposits (network, lower(from_address))
                        WHERE from_address IS NOT NULL
                    """.trimIndent(),
                ),
                Index(
                    "crypto_deposits",
                    "idx_crypto_deposits_created",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_crypto_deposits_created
                        ON crypto_deposits (created_at)
                    """.trimIndent(),
                ),
                Index(
                    "crypto_withdrawals",
                    "idx_crypto_withdrawals_to_addr_lower",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_crypto_withdrawals_to_addr_lower
                        ON crypto_withdrawals (network, lower(to_address))
                    """.trimIndent(),
                ),
                Index(
                    "crypto_withdrawals",
                    "idx_crypto_withdrawals_created",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_crypto_withdrawals_created
                        ON crypto_withdrawals (created_at)
                    """.trimIndent(),
                ),
                Index(
                    "auth_sessions",
                    "idx_auth_sessions_ip",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_auth_sessions_ip
                        ON auth_sessions (ip_address) WHERE ip_address IS NOT NULL
                    """.trimIndent(),
                ),
                Index(
                    "auth_sessions",
                    "idx_auth_sessions_created",
                    """
                    CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_auth_sessions_created
                        ON auth_sessions (created_at)
                    """.trimIndent(),
                ),
            )
    }
}
