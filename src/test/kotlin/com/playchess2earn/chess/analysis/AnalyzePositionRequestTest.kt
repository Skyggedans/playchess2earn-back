package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A bot's move is asked of the same engine as an analysis (EG-882), weakened:
 * the request carries the engine's Skill Level and a depth cap under the names
 * the engine reads (`skillLevel`, `depth`). An analysis sends neither and
 * gets the engine at full strength, as before.
 */
class AnalyzePositionRequestTest {
    private val mapper = JacksonMapper().mapper()

    @Test
    fun `a bot's request names the skill level and the depth the engine reads`() {
        val json =
            mapper.readTree(
                mapper.writeValueAsString(
                    AnalyzePositionRequest(
                        fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
                        variant = "chess",
                        moveTimeMs = 150,
                        skillLevel = 3,
                        depth = 4,
                    ),
                ),
            )

        assertThat(json["skillLevel"].asInt()).isEqualTo(3)
        assertThat(json["depth"].asInt()).isEqualTo(4)
        assertThat(json["moveTimeMs"].asInt()).isEqualTo(150)
    }

    @Test
    fun `an analysis request names neither, so the engine searches at full strength`() {
        val request = AnalyzePositionRequest(fen = "8/8/8/8/8/8/8/K6k w - - 0 1", variant = "chess", moveTimeMs = 700)

        assertThat(request.skillLevel).isNull()
        assertThat(request.depth).isNull()
    }
}
