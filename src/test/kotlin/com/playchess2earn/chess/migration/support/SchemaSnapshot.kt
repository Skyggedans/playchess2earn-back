package com.playchess2earn.chess.migration.support

import java.sql.Connection

/**
 * The `public` schema as a sorted set of one-line facts: every table, column,
 * constraint, index and sequence. Two snapshots that compare equal describe
 * the same schema, which is what "running it again changed nothing" means.
 *
 * `flyway_schema_history` is left out — its rows are the run, not the schema.
 * Constraint types are limited to primary/unique/foreign/check: PostgreSQL 18
 * also lists NOT NULL as a constraint (`contype = 'n'`), whose names are
 * generated and not worth pinning.
 */
object SchemaSnapshot {
    private val queries =
        listOf(
            """
            SELECT 'table ' || table_name
            FROM information_schema.tables
            WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'
            """,
            """
            SELECT 'column ' || table_name || '.' || column_name || ' ' || data_type
                || coalesce('(' || character_maximum_length || ')', '')
                || coalesce('(' || numeric_precision || ',' || numeric_scale || ')', '')
                || ' null=' || is_nullable || ' default=' || coalesce(column_default, '')
            FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name <> 'flyway_schema_history'
            """,
            """
            SELECT 'constraint ' || conrelid::regclass || '.' || conname || ' ' || pg_get_constraintdef(oid)
            FROM pg_constraint
            WHERE connamespace = 'public'::regnamespace
              AND contype IN ('p', 'u', 'f', 'c')
              AND conrelid::regclass::text <> 'flyway_schema_history'
            """,
            """
            SELECT 'index ' || indexdef
            FROM pg_indexes
            WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'
            """,
            """
            SELECT 'sequence ' || sequencename || ' increment=' || increment_by
            FROM pg_sequences
            WHERE schemaname = 'public'
            """,
        )

    fun of(connection: Connection): List<String> =
        queries
            .flatMap { query ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(query.trimIndent()).use { rows ->
                        generateSequence { if (rows.next()) rows.getString(1) else null }.toList()
                    }
                }
            }.sorted()

    /** Every index and constraint name in the schema, for containment checks. */
    fun objectNames(connection: Connection): Set<String> =
        connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    """
                    SELECT indexname FROM pg_indexes WHERE schemaname = 'public'
                    UNION
                    SELECT conname FROM pg_constraint WHERE connamespace = 'public'::regnamespace
                    """.trimIndent(),
                ).use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toSet() }
        }
}
