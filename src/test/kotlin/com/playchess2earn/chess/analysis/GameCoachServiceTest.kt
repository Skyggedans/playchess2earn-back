package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.CoachQuestionDto
import com.playchess2earn.chess.analysis.dto.CoachTurnDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional

/**
 * The post-game coach (EG-794): a signed-in player's question about a finished
 * round, answered by Claude from the round's engine analysis, two free a day.
 *
 * The coach sees the engine's best moves, so it is shut while any round of the
 * game is being played; it needs the analysis, so it waits for READY; and a
 * question is counted only when it will really be asked — every other refusal
 * comes first, and a question the model refused or failed is given back.
 */
class GameCoachServiceTest {
    private val client = mock(ClaudeClient::class.java)
    private val games = mock(GameRepository::class.java)
    private val rounds = mock(GameRoundRepository::class.java)
    private val analyses = mock(GameAnalysisRepository::class.java)
    private val usage = mock(CoachQuestionUsageRepository::class.java)

    // 23:59 UTC is still the 23rd, wherever the player is.
    private val clock = Clock.fixed(Instant.parse("2026-11-23T23:59:30Z"), ZoneOffset.UTC)
    private val today = LocalDate.parse("2026-11-23")

    private fun service(anthropic: AnthropicProperties = AnthropicProperties(enabled = true, apiKey = "key")) =
        GameCoachService(
            client = client,
            briefer = CoachFakes.briefer(),
            gameRepository = games,
            gameRoundRepository = rounds,
            gameAnalysisRepository = analyses,
            usageRepository = usage,
            anthropic = anthropic,
            coach = CoachProperties(freeQuestionsPerDay = 2),
            clock = clock,
        )

    private fun question(
        text: String = "Why did I lose?",
        history: List<CoachTurnDto> = emptyList(),
        round: Int? = null,
        lang: String? = "ru",
        ply: Int? = null,
    ) = CoachQuestionDto(round = round, ply = ply, lang = lang, question = text, history = history)

    private class RecordingSink : CoachSink {
        val deltas = mutableListOf<String>()
        var done: Int? = null
        var error: Pair<String, Int>? = null

        override fun delta(text: String) {
            deltas += text
        }

        override fun done(remainingFreeQuestions: Int) {
            done = remainingFreeQuestions
        }

        override fun error(
            code: String,
            message: String,
            remainingFreeQuestions: Int,
        ) {
            error = code to remainingFreeQuestions
        }
    }

    @BeforeEach
    fun setUp() {
        val game = CoachFakes.game(variant = GameVariant.ANTICHESS)

        given(games.findById("g1")).willReturn(Optional.of(game))
        given(analyses.findById(GameAnalysisId("g1", 1))).willReturn(Optional.of(CoachFakes.analysis(CoachFakes.e4f6)))
        given(usage.reserve(7L, today, 2)).willReturn(1)
        given(usage.questionsOn(7L, today)).willReturn(1)
    }

    // Launders a Mockito matcher or captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun refusalOf(call: () -> Unit): CodedApiException {
        val thrown = runCatching(call).exceptionOrNull()

        assertThat(thrown).isInstanceOf(CodedApiException::class.java)

        return thrown as CodedApiException
    }

    private fun neverCounted() {
        verify(usage, never()).reserve(anyLong(), nn(any(LocalDate::class.java)), anyInt())
        verifyNoInteractions(client)
    }

    @Test
    fun `a question about a game still being played is refused before it is counted`() {
        val game = CoachFakes.game(status = GameStatus.PROGRESS)

        given(games.findById("g1")).willReturn(Optional.of(game))

        val refusal = refusalOf { service().open("g1", 7L, question()) }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(refusal.code).isEqualTo(ApiErrorCode.COACH_GAME_NOT_FINISHED)
        neverCounted()
    }

    @Test
    fun `a past round is closed too while the series goes on`() {
        val game = CoachFakes.game(status = GameStatus.PROGRESS, currentRound = 2)

        given(games.findById("g1")).willReturn(Optional.of(game))

        val refusal = refusalOf { service().open("g1", 7L, question(round = 1)) }

        assertThat(refusal.code).isEqualTo(ApiErrorCode.COACH_GAME_NOT_FINISHED)
        neverCounted()
    }

    @Test
    fun `a question before the engine analysis is ready is refused before it is counted`() {
        given(analyses.findById(GameAnalysisId("g1", 1)))
            .willReturn(Optional.of(CoachFakes.analysis(status = GameAnalysisStatus.RUNNING)))

        val refusal = refusalOf { service().open("g1", 7L, question()) }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(refusal.code).isEqualTo(ApiErrorCode.COACH_ANALYSIS_NOT_READY)
        neverCounted()
    }

    @Test
    fun `a round nobody analysed is not ready either`() {
        given(analyses.findById(GameAnalysisId("g1", 1))).willReturn(Optional.empty())

        assertThat(refusalOf { service().open("g1", 7L, question()) }.code).isEqualTo(ApiErrorCode.COACH_ANALYSIS_NOT_READY)
    }

    @Test
    fun `no such game, or a round it has not reached, is a 404`() {
        given(games.findById("nope")).willReturn(Optional.empty())

        assertThatThrownBy { service().open("nope", 7L, question()) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.NOT_FOUND)
        assertThatThrownBy { service().open("g1", 7L, question(round = 3)) }
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `with Claude off, or on without a key, the coach is unavailable and nothing is counted`() {
        val off = refusalOf { service(AnthropicProperties(enabled = false, apiKey = "key")).open("g1", 7L, question()) }
        val keyless = refusalOf { service(AnthropicProperties(enabled = true, apiKey = "")).open("g1", 7L, question()) }

        assertThat(off.statusCode).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
        assertThat(off.code).isEqualTo(ApiErrorCode.COACH_UNAVAILABLE)
        assertThat(keyless.code).isEqualTo(ApiErrorCode.COACH_UNAVAILABLE)
        neverCounted()
    }

    @Test
    fun `the third question of a day is refused as over the free allowance, and Claude is never asked`() {
        given(usage.reserve(7L, today, 2)).willReturn(0)

        val refusal = refusalOf { service().open("g1", 7L, question()) }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.PAYMENT_REQUIRED)
        assertThat(refusal.code).isEqualTo(ApiErrorCode.COACH_QUOTA_EXCEEDED)
        verifyNoInteractions(client)
    }

    @Test
    fun `a counted question says how many free ones are left today`() {
        val session = service().open("g1", 7L, question())

        verify(usage).reserve(7L, today, 2)
        assertThat(session.day).isEqualTo(today)
        assertThat(session.remainingFreeQuestions).isEqualTo(1)
    }

    @Test
    fun `the question is asked after the conversation so far, about the round's briefing`() {
        val history =
            listOf(
                CoachTurnDto(role = "assistant", text = "Welcome!"),
                CoachTurnDto(role = "user", text = "What was my worst move?"),
                CoachTurnDto(role = "assistant", text = "1... f6."),
            )

        val request = service().open("g1", 7L, question(text = "What should I have played?", history = history)).request

        assertThat(request.purpose).isEqualTo("coach")
        assertThat(request.instructions).isEqualTo(CoachPrompts.INSTRUCTIONS)
        assertThat(request.context).contains("Variant: Antichess").contains("Engine's better move: e5; engine line: e5 Nf3.")
        // A conversation opens with the player: the greeting before the first question goes.
        assertThat(request.turns.map { it.role }).containsExactly(ClaudeRole.USER, ClaudeRole.ASSISTANT, ClaudeRole.USER)
        assertThat(request.turns[0].text).isEqualTo("What was my worst move?")
        assertThat(request.turns.last().text)
            .contains("Language: ru")
            .endsWith("Question: What should I have played?")
    }

    @Test
    fun `a question in a language the site does not offer is answered in English`() {
        val request = service().open("g1", 7L, question(lang = "tlh")).request

        assertThat(request.turns.last().text).contains("Language: en")
    }

    @Test
    fun `a regional language tag is answered in the site language it belongs to`() {
        val request = service().open("g1", 7L, question(lang = "pt-BR")).request

        assertThat(request.turns.last().text).contains("Language: pt").doesNotContain("pt-BR")
    }

    @Test
    fun `a recap and a question about the same round share the cached prefix`() {
        val coach = service().open("g1", 7L, question()).request
        val recap = CoachFakes.briefer().brief(CoachFakes.game(variant = GameVariant.ANTICHESS), null, CoachFakes.analysis(CoachFakes.e4f6))

        assertThat(coach.context).isEqualTo(recap)
    }

    @Test
    fun `a question about one move carries that move's focus in the question turn, and the briefing stays the cached one`() {
        val request = service().open("g1", 7L, question(text = "Why is this a mistake?", ply = 2)).request
        val question = request.turns.last().text

        assertThat(question)
            .contains("<move>")
            .contains("Ply 2: 1... f6 (Black, bob)")
            .contains("Position before the move (FEN): rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1")
            .contains("Engine evaluation before the move: +0.30; after it: +1.20")
            .contains("Judgment: MISTAKE, losing 90 centipawns.")
            .contains("Engine's better move: e5; engine line: e5 Nf3.")
            .contains("Answer about this move")
            .endsWith("Question: Why is this a mistake?")
        // The focus rides in the user turn: the briefing is byte for byte the
        // one a question about the whole game sends, so the cache still hits.
        assertThat(request.context).isEqualTo(service().open("g1", 7L, question()).request.context)
        assertThat(request.context).doesNotContain("<move>")
    }

    @Test
    fun `the first move's focus says there is no evaluation before it and judges nothing it was not judged`() {
        val question = service().open("g1", 7L, question(ply = 1)).request.turns.last().text

        assertThat(question)
            .contains("Ply 1: 1. e4 (White, alice)")
            .contains("Engine evaluation before the move: not given; after it: +0.30")
            .contains("Judgment: none")
    }

    @Test
    fun `a question about the whole game carries no move focus`() {
        val question = service().open("g1", 7L, question()).request.turns.last().text

        assertThat(question).doesNotContain("<move>").doesNotContain("Answer about this move")
    }

    @Test
    fun `a move the round does not have is a 400, refused before the question is counted`() {
        listOf(0, -1, 3).forEach { ply ->
            assertThatThrownBy { service().open("g1", 7L, question(ply = ply)) }
                .isInstanceOf(ApiException::class.java)
                .extracting { (it as ApiException).statusCode }
                .isEqualTo(HttpStatus.BAD_REQUEST)
        }
        neverCounted()
    }

    @Test
    fun `an answer is streamed delta by delta and closed with the free questions left`() {
        val session = service().open("g1", 7L, question())
        given(client.stream(nn(any(ClaudeRequest::class.java)), nn(any()))).willAnswer { call ->
            @Suppress("UNCHECKED_CAST")
            val onText = call.arguments[1] as (String) -> Unit

            onText("Play ")
            onText("e5.")
            ClaudeReply.Answer("Play e5.")
        }
        val sink = RecordingSink()

        service().answer(session, sink)

        assertThat(sink.deltas).containsExactly("Play ", "e5.")
        assertThat(sink.done).isEqualTo(1)
        assertThat(sink.error).isNull()
        verify(usage, never()).release(anyLong(), nn(any(LocalDate::class.java)))
    }

    @Test
    fun `a refused question is given back and closed with COACH_REFUSED`() {
        val session = service().open("g1", 7L, question())
        given(client.stream(nn(any(ClaudeRequest::class.java)), nn(any()))).willReturn(ClaudeReply.Refused)
        given(usage.questionsOn(7L, today)).willReturn(0)
        val sink = RecordingSink()

        service().answer(session, sink)

        verify(usage).release(7L, today)
        assertThat(sink.error).isEqualTo("COACH_REFUSED" to 2)
        assertThat(sink.done).isNull()
    }

    @Test
    fun `a failed call is given back and closed with COACH_FAILED`() {
        val session = service().open("g1", 7L, question())
        given(client.stream(nn(any(ClaudeRequest::class.java)), nn(any()))).willThrow(IllegalStateException("overloaded"))
        given(usage.questionsOn(7L, today)).willReturn(0)
        val sink = RecordingSink()

        service().answer(session, sink)

        verify(usage).release(7L, today)
        assertThat(sink.error).isEqualTo("COACH_FAILED" to 2)
    }

    @Test
    fun `a player who left mid-answer keeps the question counted`() {
        val session = service().open("g1", 7L, question())
        given(client.stream(nn(any(ClaudeRequest::class.java)), nn(any())))
            .willThrow(CoachClientGoneException(IOException("Broken pipe")))

        service().answer(session, RecordingSink())

        verify(usage, never()).release(anyLong(), nn(any(LocalDate::class.java)))
    }
}
