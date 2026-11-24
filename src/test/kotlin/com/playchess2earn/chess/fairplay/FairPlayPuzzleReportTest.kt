package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.util.Date

/**
 * Paid puzzle evidence in `fairplay_reports` (EG-818), against Postgres.
 *
 * A puzzle report shares the table with the game detector's and must never
 * leak into it: averaged into a player's game window it would read as a
 * stronger or weaker chess game, and counted on the anti-cheat card it would
 * claim boards nobody played. It is read on its own, as a hold on payouts
 * while it is open and as evidence beside the game reports in the dossier.
 */
class FairPlayPuzzleReportTest : PostgresRepositoryTest() {
    @Autowired private lateinit var repository: FairPlayReportRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var service: FairPlayPuzzleReportService

    private val longAgo = Date(0)

    @BeforeEach
    fun setUp() {
        service = FairPlayPuzzleReportService(repository)
    }

    private fun evidence(
        sessionId: String = "s1",
        heldUntil: Date? = Date(System.currentTimeMillis() + 86_400_000),
    ) = PuzzleFairPlayEvidence(
        sessionId = sessionId,
        seat = 0,
        userId = 7L,
        nickname = "ann",
        stake = BigDecimal("10"),
        risk = 82.0,
        reasons = listOf("SOLVE_RATE_ABOVE_RATING", "FAST_FLAT_TIMING"),
        heldUntil = heldUntil,
        detailsJson = """{"attempts":30}""",
    )

    private fun gameReport() =
        repository.save(
            FairPlayReport(
                gameId = "g1",
                roundNumber = 1,
                side = GameSide.WHITE,
                nickname = "ann",
                userId = 7L,
                variant = GameVariant.CLASSIC,
                speed = Speed.BLITZ,
                staked = true,
                risk = 0.4,
                insufficient = false,
            ),
        )

    @Test
    fun `a puzzle report is kept with its evidence and marked as a puzzle's`() {
        service.record(evidence())
        entityManager.flush()
        entityManager.clear()

        val stored = service.reportsFor("ann").single()

        assertThat(stored.source).isEqualTo(FairPlayReportSource.PUZZLE)
        assertThat(stored.risk).isEqualTo(82.0)
        assertThat(stored.reason).isEqualTo("SOLVE_RATE_ABOVE_RATING,FAST_FLAT_TIMING")
        assertThat(stored.staked).isTrue()
    }

    @Test
    fun `the game detector's windows never see a puzzle report`() {
        gameReport()
        service.record(evidence())
        entityManager.flush()
        entityManager.clear()

        assertThat(repository.findTop24ByNicknameAndStakedTrueOrderByCreatedAtDesc("ann").map { it.gameId }).containsExactly("g1")
        assertThat(
            repository
                .findTop24ByNicknameAndVariantAndSpeedAndStakedTrueOrderByCreatedAtDesc("ann", GameVariant.CLASSIC, Speed.BLITZ)
                .map { it.gameId },
        ).containsExactly("g1")
        assertThat(repository.findRecentlyScoredNicknames(longAgo)).containsExactly("ann")
        assertThat(repository.countVerifiedGamesSince(longAgo)).isEqualTo(1L)
    }

    @Test
    fun `an open puzzle report holds the player's payouts until it is cleared or runs out`() {
        service.record(evidence(sessionId = "s1"))
        entityManager.flush()

        assertThat(service.isHeld(7L)).isTrue()
        assertThat(service.isHeld(8L)).isFalse()

        service.clear("s1", 7L)
        entityManager.flush()

        assertThat(service.isHeld(7L)).isFalse()

        service.record(evidence(sessionId = "s2", heldUntil = Date(System.currentTimeMillis() - 1_000)))
        entityManager.flush()

        assertThat(service.isHeld(7L)).isFalse()
    }

    @Test
    fun `a session scored twice keeps one report, the latest reading`() {
        service.record(evidence())
        service.record(evidence().copy(risk = 91.0))
        entityManager.flush()
        entityManager.clear()

        assertThat(service.reportsFor("ann").map { it.risk }).containsExactly(91.0)
    }
}
