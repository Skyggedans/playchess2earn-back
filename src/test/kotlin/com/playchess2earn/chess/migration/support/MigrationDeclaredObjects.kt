package com.playchess2earn.chess.migration.support

import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import java.io.File

/**
 * Every index and constraint name the migration chain declares and does not
 * later drop — the objects a database that ran V1..V(latest) must have.
 *
 * Read off the migration sources rather than kept as a list, so a new
 * migration extends the guard by existing. The parse is deliberately simple:
 * `CREATE [UNIQUE] INDEX`, `ADD CONSTRAINT`, an inline `CONSTRAINT name …` in a
 * CREATE TABLE, and `DROP CONSTRAINT [IF EXISTS] name`, applied in file order so
 * a drop-then-add pair nets out to the add. Names generated at run time —
 * `format('… %I', …)` loops over pg_constraint — never match `\w+` after the
 * keyword and are ignored, which is right: those loops drop whatever they find
 * and the migration re-adds the name it wants.
 *
 * V56 is Kotlin, so its index names come from its source file.
 *
 * [SENTINELS] is a hand-picked subset that must always come out of the parse.
 * It is what makes a parser regression visible: shrink the regex by accident
 * and the sentinel check fails before the completeness check silently passes
 * against a smaller set.
 */
object MigrationDeclaredObjects {
    /**
     * Names the parser must find, chosen for the ways they could go missing on
     * a fresh database: the ones on Hibernate-owned tables (skipped when the
     * table is absent), the ones V2/V3 add under their own names, and the
     * partial UNIQUE indexes that carry business rules JPA cannot express.
     */
    val SENTINELS =
        setOf(
            "idx_games_settled_at",
            "idx_lobby_tournament",
            "idx_chat_messages_lobby_game_type_created",
            "idx_chat_messages_from_user",
            "idx_chat_messages_hidden",
            "idx_chat_messages_room_created",
            "fk_chat_messages_game_move_round",
            "fk_moves_round",
            "uq_game_recording_round",
            "fk_game_recording_round",
            "idx_game_rounds_ended_at",
            "idx_game_rounds_ended_status",
            "idx_lobby_pair_staked",
            "games_status_check",
            "game_rounds_status_check",
            "users_reputation_check",
            "users_provider_check",
            "user_roles_roles_check",
            "notifications_type_check",
            "chat_messages_type_check",
            "lobby_type_check",
            "games_conclusion_reason_check",
            "uq_chat_mutes_case",
            "user_wallets_address_lower",
            "idx_tournament_reminders_user",
            "uq_kyc_verifications_open",
            "uq_crypto_deposit_intents_open",
            "uq_maintenance_windows_open",
            "uq_collusion_findings_pair",
            "uq_linked_verified_identity",
        )

    private val version = Regex("""V(\d+)__""")
    private val comment = Regex("""--[^\n]*""")
    private val declaration =
        Regex(
            """CREATE\s+(?:UNIQUE\s+)?INDEX\s+(?:CONCURRENTLY\s+)?(?:IF\s+NOT\s+EXISTS\s+)?(\w+)""" +
                """|ADD\s+CONSTRAINT\s+(\w+)""" +
                """|(?m:^)\s*CONSTRAINT\s+(\w+)\s+(?:UNIQUE|CHECK|FOREIGN|PRIMARY)""" +
                """|DROP\s+CONSTRAINT\s+(?:IF\s+EXISTS\s+)?(\w+)""",
            RegexOption.IGNORE_CASE,
        )
    private val kotlinIndexName = Regex(""""(idx_[a-z_]+)"""")

    fun names(): Set<String> {
        val declared = linkedSetOf<String>()

        sqlMigrations().forEach { sql ->
            declaration.findAll(comment.replace(sql, "")).forEach { match ->
                val (index, added, inline, dropped) = match.destructured

                when {
                    dropped.isNotEmpty() -> declared.remove(dropped.lowercase())
                    index.isNotEmpty() -> declared.add(index.lowercase())
                    added.isNotEmpty() -> declared.add(added.lowercase())
                    inline.isNotEmpty() -> declared.add(inline.lowercase())
                }
            }
        }

        declared.addAll(collusionIndexes())

        return declared
    }

    private fun sqlMigrations(): List<String> =
        PathMatchingResourcePatternResolver()
            .getResources("classpath*:db/migration/V*.sql")
            .sortedBy { version.find(it.filename!!)!!.groupValues[1].toInt() }
            .map { it.inputStream.bufferedReader().readText() }

    private fun collusionIndexes(): Set<String> {
        val source = File("src/main/kotlin/db/migration/V56__Collusion_indexes.kt")

        check(source.isFile) { "V56 source not found at ${source.absolutePath}; run from the project directory" }

        return kotlinIndexName.findAll(source.readText()).map { it.groupValues[1] }.toSet()
    }
}
