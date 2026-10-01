package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.PostgresRepositoryTest
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.Date

/**
 * A case's evidence and a reviewer's rationale are prose, against Postgres
 * (EG-500).
 *
 * Their migrations declared TEXT, but the entities left the columns at the
 * varchar(255) of an unqualified String and `ddl-auto: update` narrowed them to
 * that on every database. A report described in more than 255 characters could
 * not open a case, and a reviewer who explained a vote in more than that could
 * not seal it: both failed on save with "value too long".
 */
class TribunalTextRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var cases: TribunalCaseRepository

    @Autowired private lateinit var votes: TribunalVoteRepository

    @Autowired private lateinit var entityManager: EntityManager

    private fun reload() {
        entityManager.flush()
        entityManager.clear()
    }

    @Test
    fun `a case keeps its evidence and its penalty summary whole`() {
        // What a report says in its own words, about four times what fitted.
        val evidence =
            (
                "Moves 12 to 41 match the engine's first line, including 27.Rxd4, which no human plays " +
                    "without calculating the rook sacrifice to the end. "
            ).repeat(8)
        val penaltySummary = "−40 reputation · winnings from the flagged games returned · ".repeat(6)

        val id =
            cases
                .save(
                    TribunalCase(
                        type = TribunalCaseType.ENGINE_ASSISTANCE,
                        accusedNickname = "suspect",
                        evidence = evidence,
                        status = CaseStatus.RESOLVED,
                        verdict = Verdict.GUILTY,
                        penaltySummary = penaltySummary,
                        openedAt = Date(),
                    ),
                ).id!!

        reload()

        val stored = cases.findById(id).get()

        assertThat(stored.evidence).isEqualTo(evidence).hasSizeGreaterThan(255)
        assertThat(stored.penaltySummary).isEqualTo(penaltySummary).hasSizeGreaterThan(255)
    }

    @Test
    fun `a reviewer's rationale is sealed whole`() {
        val rationale =
            (
                "I replayed the game twice. White's play from move 12 is flawless and instant, while the " +
                    "clock shows the same eight seconds per move in won and lost positions alike. "
            ).repeat(12)

        val id =
            votes
                .save(
                    TribunalVote(
                        caseId = 1,
                        reviewerNickname = "reviewer",
                        vote = VoteChoice.GUILTY,
                        rationale = rationale,
                        sealedAt = Date(),
                    ),
                ).id!!

        reload()

        assertThat(votes.findById(id).get().rationale).isEqualTo(rationale).hasSizeGreaterThan(255)
    }
}
