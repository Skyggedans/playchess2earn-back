package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.analysis.AnalysisProperties
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.math.BigDecimal
import java.time.Instant

class CollusionScanServiceTest {
    private val roundRepository = mock(CollusionRoundRepository::class.java)
    private val findingRepository = mock(CollusionFindingRepository::class.java)
    private val properties = CollusionProperties()
    private val detector = ResignedWinningDetector(properties)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun service(
        collusion: CollusionProperties = properties,
        isAnalysisEnabled: Boolean = true,
    ) = CollusionScanService(
        roundRepository = roundRepository,
        findingRepository = findingRepository,
        detector = ResignedWinningDetector(collusion),
        properties = collusion,
        analysisProperties = AnalysisProperties(enabled = isAnalysisEnabled),
        antiCheat = AntiCheatProperties(),
    )

    private fun round(
        status: String = "RESIGN",
        fen: String = "8/8/8/8/8/8/8/8 w - - 0 1",
        cp: Int? = 500,
        winnerSide: String? = "BLACK",
        halfMoves: Int = 40,
        concludedBy: String? = "alice",
    ) = object : ConcludedRound {
        override fun getGameId() = "g1"

        override fun getRoundNumber() = 1

        override fun getStatus() = status

        override fun getFen() = fen

        override fun getEvaluationCp() = cp

        override fun getEvaluationMate(): Int? = null

        override fun getWinnerSide() = winnerSide

        override fun getHalfMoves() = halfMoves

        override fun getConcludedBy() = concludedBy

        override fun getWhiteNickname() = "alice"

        override fun getBlackNickname() = "bob"

        override fun getWhitePlayerId() = 1L

        override fun getBlackPlayerId() = 2L

        override fun getBet(): BigDecimal = BigDecimal.TEN
    }

    private fun found(vararg rounds: ConcludedRound) {
        given(
            roundRepository.findConcludedRounds(
                nn(any()),
                nn(any(Instant::class.java)),
                nn(any(BigDecimal::class.java)),
                anyInt(),
            ),
        ).willReturn(rounds.toList())
    }

    private fun stored(finding: CollusionFinding?) {
        given(
            findingRepository.findByTypeAndGameIdAndRoundNumberAndSideAndModelVersion(
                nn(any(CollusionFindingType::class.java)),
                anyString(),
                anyInt(),
                nn(any(GameSide::class.java)),
                anyInt(),
            ),
        ).willReturn(finding)
    }

    private fun saved(): CollusionFinding {
        val captor = ArgumentCaptor.forClass(CollusionFinding::class.java)

        verify(findingRepository).save(nn(captor.capture()))

        return captor.value
    }

    @Test
    fun `a resignation from a winning position is recorded against the resigner`() {
        found(round())
        stored(null)

        assertThat(service().scan()).isEqualTo(1)

        val finding = saved()

        assertThat(finding.type).isEqualTo(CollusionFindingType.RESIGNED_FROM_WINNING)
        assertThat(finding.side).isEqualTo(GameSide.WHITE)
        assertThat(finding.nickname).isEqualTo("alice")
        assertThat(finding.userId).isEqualTo(1L)
        assertThat(finding.opponentNickname).isEqualTo("bob")
        assertThat(finding.concederCp).isEqualTo(500)
        assertThat(finding.status).isEqualTo(CollusionFindingStatus.OPEN)
    }

    @Test
    fun `a resignation from a lost position is not a finding`() {
        // The ordinary case: somebody resigned because they were losing.
        found(round(cp = -500))
        stored(null)

        assertThat(service().scan()).isZero()

        verify(findingRepository, never()).save(nn(any(CollusionFinding::class.java)))
    }

    @Test
    fun `re-scanning the same round rewrites its finding rather than duplicating it`() {
        val existing =
            CollusionFinding(
                id = 5L,
                type = CollusionFindingType.RESIGNED_FROM_WINNING,
                gameId = "g1",
                roundNumber = 1,
                side = GameSide.WHITE,
            )

        found(round())
        stored(existing)

        service().scan()

        assertThat(saved().id).isEqualTo(5L)
    }

    @Test
    fun `a finding an admin already judged is left alone`() {
        // Re-judging must not quietly reopen something that was dismissed.
        val dismissed =
            CollusionFinding(
                id = 5L,
                type = CollusionFindingType.RESIGNED_FROM_WINNING,
                gameId = "g1",
                roundNumber = 1,
                side = GameSide.WHITE,
                status = CollusionFindingStatus.DISMISSED,
            )

        found(round())
        stored(dismissed)

        assertThat(service().scan()).isZero()

        verify(findingRepository, never()).save(nn(any(CollusionFinding::class.java)))
    }

    @Test
    fun `an agreed draw is attributed to whoever proposed it`() {
        found(round(status = "DRAW", winnerSide = null, concludedBy = "bob", cp = -500))
        stored(null)

        assertThat(service().scan()).isEqualTo(1)

        val finding = saved()

        assertThat(finding.type).isEqualTo(CollusionFindingType.AGREED_DRAW_FROM_WINNING)
        assertThat(finding.side).isEqualTo(GameSide.BLACK)
        assertThat(finding.nickname).isEqualTo("bob")
    }

    @Test
    fun `a draw nobody is recorded as proposing is skipped`() {
        // Every stalemate and threefold looks like this, and so does every
        // agreed draw from before `concluded_by` existed.
        found(round(status = "DRAW", winnerSide = null, concludedBy = null, cp = -500))
        stored(null)

        assertThat(service().scan()).isZero()
    }

    @Test
    fun `with the engine off nothing can be judged`() {
        found(round())
        stored(null)

        assertThat(service(isAnalysisEnabled = false).scan()).isZero()

        verify(findingRepository, never()).save(nn(any(CollusionFinding::class.java)))
    }

    @Test
    fun `a disabled detector does not even look`() {
        val off = service(collusion = CollusionProperties(enabled = false))

        assertThat(off.scan()).isZero()

        verifyNoInteractions(roundRepository)
        verifyNoInteractions(findingRepository)
    }

    @Test
    fun `nothing concluded means nothing recorded`() {
        found()

        assertThat(service().scan()).isZero()
    }

    @Test
    fun `the model version travels onto the finding`() {
        found(round())
        stored(null)

        service(collusion = CollusionProperties(modelVersion = 7)).scan()

        assertThat(saved().modelVersion).isEqualTo(7)
    }
}
