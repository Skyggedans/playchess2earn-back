package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.fairplay.FairPlayQueryService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.StakedSeriesFixture
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.PRE_V123
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.money.EarningsQueryService
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.user.UserRepository
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.SessionFactory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.util.Date

/**
 * The archive names each case's game (EG-576) off the rounds as Postgres has
 * them, and reads them for the whole page at once. See [StakedSeriesFixture]
 * for what was played: in SERIES the colours swap every round, so who sat
 * across from the accused is a question about the round, never the game.
 */
@TestPropertySource(properties = ["spring.jpa.properties.hibernate.generate_statistics=true"])
class TribunalArchiveGamesTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    @Autowired private lateinit var cases: TribunalCaseRepository

    @Autowired private lateinit var votes: TribunalVoteRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    private lateinit var fixture: StakedSeriesFixture
    private lateinit var service: TribunalQueryService

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()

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
    fun `each case names the round it is about and whoever sat across from the accused in it`() {
        val roundFour = decided(SERIES, 4, accused = fixture.rook.nickname)
        val roundOne = decided(SERIES, 1, accused = fixture.rook.nickname)
        val oldSeries = decided(PRE_V123, 2, accused = fixture.zoe.nickname)

        val archive = service.archive().items.associateBy { it.id }
        val four = archive.getValue(roundFour).game

        // Round 4: Rook white, Zoe black.
        assertThat(four?.gameId).isEqualTo(SERIES)
        assertThat(four?.roundNumber).isEqualTo(4)
        assertThat(four?.opponentNickname).isEqualTo(fixture.zoe.nickname)
        assertThat(four?.timeBase).isEqualTo(300_000)
        assertThat(four?.timeIncrement).isEqualTo(0)
        assertThat(four?.stake).isEqualByComparingTo("10")
        assertThat(four?.playedAt).isEqualTo(Instant.parse("2026-08-18T11:00:00Z").toEpochMilli())
        // Round 1: Zoe white, Rook black — the colours of the round, not the game's row.
        assertThat(archive.getValue(roundOne).game?.opponentNickname).isEqualTo(fixture.zoe.nickname)
        assertThat(archive.getValue(roundOne).game?.playedAt).isEqualTo(Instant.parse("2026-08-18T10:00:00Z").toEpochMilli())
        // Round 2 of the old series: Rook white, Zoe black, staked 5.
        assertThat(archive.getValue(oldSeries).game?.opponentNickname).isEqualTo(fixture.rook.nickname)
        assertThat(archive.getValue(oldSeries).game?.stake).isEqualByComparingTo("5")
    }

    @Test
    fun `a page of cases costs three statements however many games it names - the cases, their votes, their rounds`() {
        val mine =
            setOf(
                decided(SERIES, 4, accused = fixture.rook.nickname),
                decided(SERIES, 1, accused = fixture.rook.nickname),
                decided(PRE_V123, 2, accused = fixture.zoe.nickname),
                decided(null, null, accused = fixture.zoe.nickname),
            )

        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics

        statistics.clear()

        val archive = service.archive().items.filter { it.id in mine }

        assertThat(archive).hasSize(4)
        assertThat(archive.count { it.game != null }).isEqualTo(3)
        assertThat(statistics.prepareStatementCount).isEqualTo(3)
    }

    /** A resolved engine case against [accused] on [round] of [gameId], with one sealed vote. */
    private fun decided(
        gameId: String?,
        round: Int?,
        accused: String,
    ): Long {
        val case =
            cases.save(
                TribunalCase(
                    type = TribunalCaseType.ENGINE_ASSISTANCE,
                    gameId = gameId,
                    roundNumber = round,
                    accusedNickname = accused,
                    evidence = "eg576",
                    status = CaseStatus.RESOLVED,
                    verdict = Verdict.GUILTY,
                    penaltySummary = TribunalCaseType.ENGINE_ASSISTANCE.penaltySummary,
                    resolvedAt = Date(),
                ),
            )

        votes.save(
            TribunalVote(
                caseId = case.id!!,
                reviewerNickname = "m1",
                vote = VoteChoice.GUILTY,
                rationale = "The engine lines match move for move across the game.",
                sealedAt = Date(),
            ),
        )
        entityManager.flush()
        entityManager.clear()

        return case.id!!
    }
}
