package com.playchess2earn.chess.fairplay

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.PostgresRepositoryTest
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

/**
 * Explicit, versioned, revocable consent to the fair-play system (EG-825),
 * against Postgres. Proctoring is what paid modes require; the arena is its
 * own, optional consent. A grant counts only for the version now in force.
 */
class FairPlayConsentServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var repository: FairPlayConsentRepository

    @Autowired private lateinit var entityManager: EntityManager

    private fun service(currentVersion: Int = 1) =
        FairPlayConsentService(repository, FairPlayProperties(consent = FairPlayConsentProperties(currentVersion = currentVersion)))

    private lateinit var consent: FairPlayConsentService

    @BeforeEach
    fun setUp() {
        consent = service()
    }

    @Test
    fun `a player who never consented reads the current version and no grant`() {
        val state = consent.current(7L)

        assertThat(state.currentVersion).isEqualTo(1)
        assertThat(state.proctoring).isNull()
        assertThat(state.arena).isNull()
        assertThat(consent.hasProctoringConsent(7L)).isFalse()
    }

    @Test
    fun `a proctoring grant for the current version is recorded with where it came from`() {
        val before = System.currentTimeMillis()
        val state = consent.grant(7L, FairPlayConsentScope.PROCTORING, version = 1, ip = "203.0.113.9", userAgent = "Firefox")

        assertThat(state.proctoring?.version).isEqualTo(1)
        assertThat(state.proctoring?.grantedAt).isBetween(before - 1_000, System.currentTimeMillis() + 1_000)
        assertThat(state.arena).isNull()
        assertThat(consent.hasProctoringConsent(7L)).isTrue()

        val row = repository.findAll().single()

        assertThat(row.ip).isEqualTo("203.0.113.9")
        assertThat(row.userAgent).isEqualTo("Firefox")
        assertThat(row.revokedAt).isNull()
    }

    @Test
    fun `a grant for any other version than the current one is a conflict`() {
        listOf(0, 2).forEach { version ->
            assertThatThrownBy { consent.grant(7L, FairPlayConsentScope.PROCTORING, version, null, null) }
                .isInstanceOfSatisfying(ResponseStatusException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
                }
        }

        assertThat(repository.findAll()).isEmpty()
    }

    @Test
    fun `granting twice keeps one live grant`() {
        val first = consent.grant(7L, FairPlayConsentScope.PROCTORING, 1, null, null)
        val second = consent.grant(7L, FairPlayConsentScope.PROCTORING, 1, null, null)

        assertThat(second.proctoring?.grantedAt).isEqualTo(first.proctoring?.grantedAt)
        assertThat(repository.findAll()).hasSize(1)
    }

    @Test
    fun `revoking closes paid modes again and keeps the record`() {
        consent.grant(7L, FairPlayConsentScope.PROCTORING, 1, null, null)

        val state = consent.revoke(7L, FairPlayConsentScope.PROCTORING)

        assertThat(state.proctoring).isNull()
        assertThat(consent.hasProctoringConsent(7L)).isFalse()
        assertThat(repository.findAll().single().revokedAt).isNotNull()

        val again = consent.grant(7L, FairPlayConsentScope.PROCTORING, 1, null, null)

        assertThat(again.proctoring).isNotNull()
        assertThat(repository.findAll()).hasSize(2)
    }

    @Test
    fun `the arena is its own consent, independent of proctoring`() {
        val state = consent.grant(7L, FairPlayConsentScope.ARENA, 1, null, null)

        assertThat(state.arena?.version).isEqualTo(1)
        assertThat(state.proctoring).isNull()
        assertThat(consent.hasProctoringConsent(7L)).isFalse()

        assertThat(consent.revoke(7L, FairPlayConsentScope.ARENA).arena).isNull()
    }

    @Test
    fun `a grant for an older version reads as none once a new version is in force`() {
        consent.grant(7L, FairPlayConsentScope.PROCTORING, 1, null, null)
        entityManager.flush()

        val bumped = service(currentVersion = 2)

        assertThat(bumped.current(7L).currentVersion).isEqualTo(2)
        assertThat(bumped.current(7L).proctoring).isNull()
        assertThat(bumped.hasProctoringConsent(7L)).isFalse()
    }

    @Test
    fun `one player's consent is nobody else's`() {
        consent.grant(7L, FairPlayConsentScope.PROCTORING, 1, null, null)

        assertThat(consent.hasProctoringConsent(8L)).isFalse()
    }

    @Test
    fun `the state reads on the wire exactly as the client expects`() {
        val granted = consent.grant(7L, FairPlayConsentScope.PROCTORING, 1, null, null)
        val node = ObjectMapper().readTree(ObjectMapper().writeValueAsString(granted))

        assertThat(node.fieldNames().asSequence().toList()).containsExactlyInAnyOrder("currentVersion", "proctoring", "arena")
        assertThat(node["currentVersion"].asInt()).isEqualTo(1)
        assertThat(node["proctoring"]["version"].asInt()).isEqualTo(1)
        assertThat(node["proctoring"]["grantedAt"].isNumber).isTrue()
        assertThat(node["arena"].isNull).isTrue()
    }
}
