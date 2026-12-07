package com.playchess2earn.chess.migration

import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * The production boot sequence — Flyway, then Hibernate — against an EMPTY
 * Postgres, with Hibernate asked to VALIDATE the result instead of patching it.
 *
 * [MigrateFromEmptyDatabaseRawTest] proves the migration chain runs and leaves
 * every object the migrations declare. This one proves the other half of the
 * contract: that the schema Flyway built is the schema the entities describe,
 * so `ddl-auto: update` has nothing left to do on first boot. Two readings of
 * that, because `validate` is lenient about what it checks: Hibernate must
 * accept the schema (`ddl-auto=validate`, or the context does not start), and
 * the update script it would have run must be empty of anything but the
 * `uk<hash>` unique keys it re-creates on every boot for the eight entities
 * whose @UniqueConstraint carries no name — the residue production has always
 * carried, and not this bootstrap's to fix.
 *
 * Its own container, like every migration test: the shared harness runs with
 * Flyway off and Hibernate creating the schema, which is precisely the setup
 * this test exists to replace.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(
    properties = [
        "spring.flyway.enabled=true",
        "spring.flyway.baseline-on-migrate=true",
        "spring.flyway.baseline-version=0",
        "spring.flyway.postgresql.transactional-lock=false",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.jakarta.persistence.schema-generation.scripts.action=update",
    ],
)
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class FreshDatabaseMigrationTest {
    @Autowired
    private lateinit var flyway: Flyway

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var entityManagerFactory: EntityManagerFactory

    private val hibernateUpdateScript: List<String>
        get() =
            updateScript
                .readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("--") }
                .distinct()

    @Test
    fun `Hibernate validates the schema the migrations built`() {
        // The context booting IS the assertion: `ddl-auto=validate` fails the
        // EntityManagerFactory on the first missing table, column or sequence.
        assertThat(flyway.info().applied().map { it.version.version }).isEqualTo((1..178).map { it.toString() })
        assertThat(flyway.info().pending()).isEmpty()
    }

    private val knownDrift: Set<String>
        get() =
            javaClass.classLoader
                .getResource("db/hibernate-type-drift.txt")!!
                .readText()
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toSet()

    @Test
    fun `Hibernate has nothing to add but the unnamed unique keys it always re-creates`() {
        // What `ddl-auto: update` would have executed on this schema. A create
        // table, create sequence, add column, create index or add constraint
        // fk… line here is a gap: a migration missing, or the bootstrap
        // behind the entities. The uk<hash> drop/add pairs are
        // AbstractSchemaMigrator.applyUniqueKeys, which cannot find an unnamed
        // unique key by name and re-creates it on every boot — production
        // included — and the column-type rewrites are pinned one by one in
        // hibernate-type-drift.txt, where each is a known defect rather than a
        // silent one.
        val residue =
            Regex(
                """(?i)^alter table (if exists )?\S+ (drop constraint (if exists )?uk[0-9a-z]+|add constraint uk[0-9a-z]+ unique \(.+\));?$""",
            )
        val unexplained = hibernateUpdateScript.filterNot { it.matches(residue) || it in knownDrift }

        assertThat(unexplained).isEmpty()
    }

    @Test
    fun `every pinned drift is still one - a fixed column leaves the list`() {
        // The list is the record of which columns are still narrower than what
        // is written to them. A line whose ALTER Hibernate no longer wants is a
        // column somebody fixed, as EG-500 fixed six, and would go on reading as
        // a live defect.
        assertThat(knownDrift - hibernateUpdateScript.toSet()).isEmpty()
    }

    @Test
    fun `every column an entity declares as text is text`() {
        // The one type mismatch neither check above can see. Hibernate compares
        // a `columnDefinition = "text"` column by type alone, and to Postgres'
        // driver varchar and text are the same type, so a column the bootstrap
        // or a migration left at varchar(255) validates, and the update script
        // stays silent. games.sans was exactly that until V127 (EG-500): the
        // entity could have said text for ever without a single game getting
        // past move 30.
        val declared = mutableSetOf<String>()

        entityManagerFactory.unwrap(SessionFactoryImplementor::class.java).mappingMetamodel.forEachEntityDescriptor { entity ->
            entity.forEachSelectable { _, column ->
                if (column.columnDefinition.equals("text", ignoreCase = true)) {
                    declared += "${column.containingTableExpression}.${column.selectionExpression}"
                }
            }
        }

        val text =
            jdbc
                .queryForList(
                    "SELECT table_name || '.' || column_name FROM information_schema.columns WHERE table_schema = 'public' AND data_type = 'text'",
                    String::class.java,
                ).toSet()

        assertThat(declared).contains("games.sans", "game_rounds.sans", "tribunal_votes.rationale")
        assertThat(declared - text).isEmpty()
    }

    @Test
    fun `every AUTO-id entity has its sequence, in Hibernate's shape`() {
        // `<table>_seq`, increment 50: what Hibernate would have created, and
        // what the entities allocate ids from. Flyway's own tables carry a
        // BIGSERIAL as well; the two coexist on production for the same reason.
        val sequences =
            jdbc.queryForList(
                """
                SELECT sequencename, increment_by FROM pg_sequences
                WHERE schemaname = 'public' AND sequencename LIKE '%\_seq' AND sequencename NOT LIKE '%\_id\_seq'
                """.trimIndent(),
            )

        assertThat(sequences).hasSize(72)
        assertThat(sequences).allSatisfy { assertThat(it["increment_by"]).isEqualTo(50L) }
        assertThat(sequences.map { it["sequencename"] }).contains("users_seq", "notifications_seq", "tokens_seq", "complaints_seq", "backfill_runs_seq")
    }

    @Test
    fun `a tournament is an ordinary event unless it was made a youth one`() {
        // V141 (EG-602). NOT NULL DEFAULT FALSE: every tournament that existed
        // before the flag reads as an ordinary event, and so does a row written
        // without it, so nothing that already inserts tournaments has to learn
        // the column.
        val column =
            jdbc.queryForMap(
                "SELECT data_type, is_nullable, column_default FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'tournaments' AND column_name = 'youth'",
            )

        assertThat(column["data_type"]).isEqualTo("boolean")
        assertThat(column["is_nullable"]).isEqualTo("NO")
        assertThat(column["column_default"]).isEqualTo("false")
    }

    @Test
    fun `a campaign may record its package and when its term ends`() {
        // V142 (EG-606). Both nullable: no campaign before it has a package,
        // and a package without a term leaves ends_at empty. ends_at is a
        // TIMESTAMP like funded_at and settled_at, the type the entity's Date
        // maps to, so schema validation reads all three alike.
        fun column(name: String): Map<String, Any?> =
            jdbc.queryForMap(
                "SELECT data_type, character_maximum_length, is_nullable FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'sponsor_campaigns' AND column_name = ?",
                name,
            )

        assertThat(column("package_id")["data_type"]).isEqualTo("character varying")
        assertThat((column("package_id")["character_maximum_length"] as Number).toInt()).isEqualTo(32)
        assertThat(column("package_id")["is_nullable"]).isEqualTo("YES")
        assertThat(column("ends_at")["data_type"]).isEqualTo("timestamp without time zone")
        assertThat(column("ends_at")["data_type"]).isEqualTo(column("funded_at")["data_type"])
        assertThat(column("ends_at")["is_nullable"]).isEqualTo("YES")
    }

    @Test
    fun `a consent may be to a newsletter, a winner badge or a name in media, under one check`() {
        // V143 (EG-604). V99 wrote the CHECK inline with NEWSLETTER alone, so
        // Postgres named it sponsor_consents_purpose_check; V143 replaces it
        // under that name. One CHECK on the column, not the old one left
        // beside a wider one, or a winner's consent would still fail to save.
        val checks =
            jdbc.queryForList(
                "SELECT conname, pg_get_constraintdef(oid) AS definition FROM pg_constraint " +
                    "WHERE conrelid = 'public.sponsor_consents'::regclass AND contype = 'c'",
            ).filter { (it["definition"] as String).contains("purpose") }

        assertThat(checks.map { it["conname"] }).containsExactly("sponsor_consents_purpose_check")
        assertThat(checks.single()["definition"] as String).contains("NEWSLETTER", "WINNER_BADGE", "NAME_IN_MEDIA")
    }

    @Test
    fun `the lobby and the live games are found by status through an index`() {
        // EG-715: the lobby list, the live feed, the stale sweep and the seat
        // checks all filter on status, and neither table is ever pruned.
        val indexed =
            jdbc.queryForList(
                "SELECT tablename || '.' || indexdef FROM pg_indexes " +
                    "WHERE schemaname = 'public' AND tablename IN ('games', 'lobby')",
                String::class.java,
            )

        assertThat(indexed).anyMatch { it.startsWith("games.") && it.endsWith("USING btree (status)") }
        assertThat(indexed).anyMatch { it.startsWith("lobby.") && it.endsWith("USING btree (status)") }
    }

    @Test
    fun `a recording may record when the retention sweep purged it`() {
        // V145 (EG-639). Nullable: a recording still inside its 30 days, and
        // every one from before the sweep, was never purged. timestamptz like
        // recording_ended_at beside it, the type the entity's Instant maps to,
        // so Hibernate finds nothing to add at boot.
        fun column(name: String): Map<String, Any?> =
            jdbc.queryForMap(
                "SELECT data_type, is_nullable FROM information_schema.columns " +
                    "WHERE table_schema = 'public' AND table_name = 'game_recording' AND column_name = ?",
                name,
            )

        assertThat(column("purged_at")["data_type"]).isEqualTo("timestamp with time zone")
        assertThat(column("purged_at")["data_type"]).isEqualTo(column("recording_ended_at")["data_type"])
        assertThat(column("purged_at")["is_nullable"]).isEqualTo("YES")
    }

    @Test
    fun `the puzzle seed lands and V67 advances the sequence past it`() {
        // V45 seeds 220 puzzles through the BIGSERIAL default; V67 then moves
        // Hibernate's puzzles_seq past max(id) — on a fresh database that
        // sequence already exists (the bootstrap created it), so V67 is not a
        // no-op here and the first JPA-saved puzzle cannot collide with a seed.
        val puzzles = jdbc.queryForObject("SELECT count(*) FROM puzzles", Long::class.java)
        val next = jdbc.queryForObject("SELECT last_value FROM puzzles_seq", Long::class.java)

        assertThat(puzzles).isEqualTo(220L)
        assertThat(next).isGreaterThanOrEqualTo(220L)
    }

    @Test
    fun `the enum checks on the bootstrapped tables carry the migrations' final value lists`() {
        // V8 adds games_status_check with twelve values and V51 rewrites it
        // with FORFEIT; V66 puts MODERATOR into user_roles_roles_check. A
        // bootstrap that carried games_status_check itself would have failed
        // V8 — this pins that the chain, not the bootstrap, owns those lists.
        // V121 adds SERVICE to user_roles_roles_check the same way (V178 BOT), and V130
        // gives game_analyses (created by V7, with no CHECK) one with RUNNING.
        fun definition(name: String): String =
            jdbc.queryForObject(
                "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = ?",
                String::class.java,
                name,
            )!!

        assertThat(definition("games_status_check")).contains("FORFEIT")
        assertThat(definition("game_rounds_status_check")).contains("FORFEIT")
        assertThat(definition("user_roles_roles_check")).contains("MODERATOR", "SERVICE", "BOT")
        assertThat(definition("notifications_type_check")).contains("KYC_REJECTED")
        assertThat(definition("lobby_type_check")).contains("TOURNAMENT")
        assertThat(definition("game_analyses_status_check")).contains("RUNNING")
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("fresh")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }

        private val updateScript = Files.createTempFile("hibernate-update", ".sql").toFile().apply { deleteOnExit() }

        @JvmStatic
        @DynamicPropertySource
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            registry.add("spring.jpa.properties.jakarta.persistence.schema-generation.scripts.create-target") {
                updateScript.absolutePath
            }
        }
    }
}
