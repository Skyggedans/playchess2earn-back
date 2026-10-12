package com.playchess2earn.chess

import com.playchess2earn.chess.follow.Follow
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository

/**
 * No repository orders by id where it means time (EG-513).
 *
 * Ids come from Hibernate's pooled optimizer: each JVM reserves a block of 50
 * and hands them out itself, so with two replicas a row written later can
 * carry a lower id than an older one. "The newest" read as the highest id is
 * then an older row — a rejected KYC attempt over the draft just begun, the
 * wrong code for the resend cooldown, a list out of order. Time orders by
 * `created_at` (or the record's own moment), with the id as a tie-break only.
 *
 * So every repository method whose order starts with the id — a derived
 * `…OrderById…` or a query whose `order by` starts with one — is a failure,
 * unless [ALLOWED] names it with the reason its order means no time.
 */
class RepositoryIdOrderTest {
    private val repositories: List<Class<*>> =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .importPackages("com.playchess2earn.chess")
            .filter { it.isInterface && it.isAssignableTo(Repository::class.java) }
            .map { it.reflect() }

    @Test
    fun `no repository orders by id unless its order means no time`() {
        val orderedById = repositories.flatMap(::orderedById).toSet()

        assertThat(orderedById - ALLOWED.keys)
            .`as`("ordered by id first — order by created_at (or the record's own time), id as a tie-break, or say why here")
            .isEmpty()
    }

    @Test
    fun `every exception still names a method that orders by id`() {
        assertThat(ALLOWED.keys - repositories.flatMap(::orderedById).toSet())
            .`as`("stale exceptions")
            .isEmpty()
    }

    @Test
    fun `the scan sees both a derived order and a query's`() {
        // Not vacuous: the two shapes it looks for, in a repository of its own.
        assertThat(orderedById(Probe::class.java))
            .containsExactlyInAnyOrder("Probe.findFirstByFollowerIdOrderByIdDesc", "Probe.newestFirst")
        // And it reaches the application's repositories, and their queries.
        assertThat(repositories.size).isGreaterThan(50)
        assertThat(repositories.flatMap { r -> r.declaredMethods.filter { it.isAnnotationPresent(Query::class.java) } })
            .hasSizeGreaterThan(100)
    }

    /** The methods of [repository] whose order starts with an id, as `Repository.method`. */
    private fun orderedById(repository: Class<*>): List<String> =
        repository.declaredMethods
            .filter { method ->
                DERIVED_BY_ID.containsMatchIn(method.name) ||
                    method.getAnnotation(Query::class.java)?.value?.let(QUERY_BY_ID::containsMatchIn) == true
            }.map { "${repository.simpleName}.${it.name}" }
            .distinct()

    /** Both shapes the scan must catch. */
    @Suppress("unused")
    private interface Probe : JpaRepository<Follow, Long> {
        fun findFirstByFollowerIdOrderByIdDesc(followerId: Long): Follow?

        @Query("select f from Follow f order by f.id desc")
        fun newestFirst(): List<Follow>
    }

    private companion object {
        /** `OrderById`, `OrderByIdAsc`, `OrderByIdDesc` — the id leading, not `OrderByGameId…`. */
        val DERIVED_BY_ID = Regex("OrderById(?![a-z])")

        /** `order by id`, `order by x.id` — an id as the first key. */
        val QUERY_BY_ID = Regex("""(?i)order\s+by\s+(\w+\.)?id\b""")

        /** What orders by id on purpose, and why that order means no time. */
        val ALLOWED =
            mapOf(
                "UserRepository.lockInIdOrder" to
                    "a lock order: two settlements must take the same rows in the same order, and the id is that order",
                "ClientErrorRepository.deleteOldestBatch" to
                    "every row past the cutoff goes; the order only cuts the work into batches",
                "PuzzleSessionPlayerRepository.findBySessionIdIn" to
                    "groups the players by their session's id (a string) and seat; no time in it",
                "SponsorPromoCodeRepository.findFirstByMissionIdAndClaimedByUserIdIsNullOrderByIdAsc" to
                    "any unclaimed code is as good as another; the id only makes the pick deterministic",
                "SponsorMissionRepository.findAllByCampaignIdOrderByIdAsc" to
                    "a campaign's missions in the order they were built: time, and to be fixed, but it is " +
                    "MissionService's and SponsorMission's, which the EG-511/531/532 batch owns — left to it",
            )
    }
}
