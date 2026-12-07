package com.playchess2earn.chess.bot

import com.playchess2earn.chess.bot.dto.BotGameCreatedDto
import com.playchess2earn.chess.bot.dto.BotGameRequestDto
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The wire shape of `POST /bot-games` (EG-882): the matchmaking search's own
 * names and units for the terms — `variant`, `timeLimit`, `time` and
 * `timeIncrement` in milliseconds, `side` — plus `level`, and `gameId` back.
 */
class BotGameRequestDtoTest {
    private val mapper = JacksonMapper().mapper()
    private val validator = Validation.buildDefaultValidatorFactory().validator

    @Test
    fun `the request reads the matchmaking search's names and units, side defaulting to random`() {
        val request =
            mapper.readValue(
                """{"variant":"ANTICHESS","timeLimit":"LIMITED","time":300000,"timeIncrement":3000,"level":"HARD"}""",
                BotGameRequestDto::class.java,
            )

        assertThat(request).isEqualTo(
            BotGameRequestDto(
                variant = GameVariant.ANTICHESS,
                timeLimit = GameTimeLimit.LIMITED,
                time = 300_000,
                timeIncrement = 3_000,
                side = GameSideSelection.RANDOM,
                level = BotLevel.HARD,
            ),
        )
    }

    @Test
    fun `a negative time or increment is refused at the edge`() {
        val request =
            BotGameRequestDto(
                variant = GameVariant.CLASSIC,
                timeLimit = GameTimeLimit.LIMITED,
                time = -1,
                timeIncrement = -1,
                level = BotLevel.EASY,
            )

        assertThat(validator.validate(request).map { it.propertyPath.toString() }).containsExactlyInAnyOrder("time", "timeIncrement")
    }

    @Test
    fun `the answer names the game`() {
        assertThat(mapper.readTree(mapper.writeValueAsString(BotGameCreatedDto("abc123")))["gameId"].asText()).isEqualTo("abc123")
    }
}
