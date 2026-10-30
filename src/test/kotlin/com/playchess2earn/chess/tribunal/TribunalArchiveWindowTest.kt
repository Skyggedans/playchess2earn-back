package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.fairplay.FairPlayQueryService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.money.EarningsQueryService
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.user.UserRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.Date

/**
 * The verdict archive, windowed and paged (EG-657).
 *
 * It was labelled "Last 30 days" and was nothing of the kind: the endpoint
 * took no arguments, the query read the whole table, and the client built
 * every row it got into a non-lazy column. Small today; unbounded.
 *
 * Keyset rather than offset, for the reason EG-633 documents: a case resolved
 * while somebody is reading would shift an offset window under them and serve
 * a row twice. The cursor is the server's own, because two cases can share a
 * resolution instant and only the id tells them apart.
 */
class TribunalArchiveWindowTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var cases: TribunalCaseRepository

    @Autowired private lateinit var votes: TribunalVoteRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    private lateinit var service: TribunalQueryService

    private val noon = Instant.parse("2026-10-20T12:00:00Z")

    @BeforeEach
    fun setUp() {
        val props = TribunalProperties()

        service =
            TribunalQueryService(
                cases,
                votes,
                mock(TribunalModeratorService::class.java),
                users,
                mock(FairPlayQueryService::class.java),
                TribunalAppealPolicy(cases, props),
                mock(ModeratorBondService::class.java),
                mock(CalibrationService::class.java),
                props,
                refunds,
                games,
                mock(EarningsQueryService::class.java),
            )
    }

    @Test
    fun `with no window and no cursor it answers as it always did`() {
        val newer = decided("a", noon)
        val older = decided("b", noon.minusSeconds(3600))

        val page = service.archive(from = null, to = null, after = null, size = 50)

        assertThat(page.items.map { it.id }).containsExactly(newer, older)
        assertThat(page.hasMore).isFalse()
        assertThat(page.nextCursor).isNull()
    }

    @Test
    fun `a window keeps only what was decided inside it`() {
        decided("old", noon.minusSeconds(40 * 86_400))
        val recent = decided("recent", noon.minusSeconds(86_400))

        val page =
            service.archive(
                from = noon.minusSeconds(30 * 86_400).toEpochMilli(),
                to = noon.toEpochMilli(),
                after = null,
                size = 50,
            )

        assertThat(page.items.map { it.id }).containsExactly(recent)
    }

    /**
     * A page size of one is the only way to see a tie: two cases resolved at
     * the same instant, which an ordering on time alone can serve twice or
     * skip entirely.
     */
    @Test
    fun `two cases resolved at the same instant are paged without repeating or losing one`() {
        val first = decided("tie-1", noon)
        val second = decided("tie-2", noon)

        val seen = mutableListOf<Long>()
        var cursor: String? = null

        repeat(2) {
            val page = service.archive(from = null, to = null, after = cursor, size = 1)

            seen += page.items.map { it.id }
            cursor = page.nextCursor
        }

        assertThat(seen).containsExactlyInAnyOrder(first, second)
        assertThat(seen.distinct()).hasSize(2)
    }

    @Test
    fun `the last page says there is nothing more to ask for`() {
        decided("only", noon)

        val page = service.archive(from = null, to = null, after = null, size = 50)

        assertThat(page.hasMore).isFalse()
        assertThat(page.nextCursor).isNull()
    }

    @Test
    fun `a full page says there may be more`() {
        decided("a", noon)
        decided("b", noon.minusSeconds(60))

        val page = service.archive(from = null, to = null, after = null, size = 1)

        assertThat(page.items).hasSize(1)
        assertThat(page.hasMore).isTrue()
        assertThat(page.nextCursor).isNotNull()
    }

    /** A resolved engine case against nobody in particular, decided at [at]. */
    private fun decided(
        accused: String,
        at: Instant,
    ): Long {
        val case =
            cases.save(
                TribunalCase(
                    type = TribunalCaseType.ENGINE_ASSISTANCE,
                    accusedNickname = accused,
                    evidence = "eg657",
                    status = CaseStatus.RESOLVED,
                    verdict = Verdict.GUILTY,
                    penaltySummary = TribunalCaseType.ENGINE_ASSISTANCE.penaltySummary,
                    resolvedAt = Date.from(at),
                ),
            )

        votes.save(
            TribunalVote(
                caseId = case.id!!,
                reviewerNickname = "m1",
                vote = VoteChoice.GUILTY,
                rationale = "The engine lines match move for move across the game.",
                sealedAt = Date.from(at),
            ),
        )
        entityManager.flush()
        entityManager.clear()

        return case.id!!
    }
}
