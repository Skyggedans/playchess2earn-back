package com.playchess2earn.chess.puzzle

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveDto
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveTelemetryDto
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The client telemetry a puzzle move carries (EG-821), validated as Spring
 * would — there is no MockMvc here, so a constraint in the wrong position
 * would go unnoticed.
 */
class PuzzleMoveTelemetryDtoTest {
    private val validator = Validation.buildDefaultValidatorFactory().validator

    private val json = jacksonObjectMapper()

    private fun violations(dto: PuzzleMoveDto): List<String> = validator.validate(dto).map { it.propertyPath.toString() }.sorted()

    private fun telemetry(
        blurCount: Int = 0,
        hiddenMs: Long = 0,
        pointerEvents: Int = 12,
        inputKind: String = "drag",
        platform: String = "web",
    ) = PuzzleMoveTelemetryDto(
        blurCount = blurCount,
        hiddenMs = hiddenMs,
        pointerEvents = pointerEvents,
        hoveredBeforeMove = true,
        inputKind = inputKind,
        webdriver = false,
        platform = platform,
    )

    private fun move(telemetry: PuzzleMoveTelemetryDto?) = PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8", telemetry = telemetry)

    @Test
    fun `a move with no telemetry is valid, as an old client sends it`() {
        assertThat(violations(move(null))).isEmpty()
    }

    @Test
    fun `an old client's body without the field still reads`() {
        val dto = json.readValue<PuzzleMoveDto>("""{"ordinal":0,"ply":0,"uci":"a1a8","clientElapsedMs":900}""")

        assertThat(dto.telemetry).isNull()
        assertThat(violations(dto)).isEmpty()
    }

    @Test
    fun `a new client's telemetry reads and is valid`() {
        val dto =
            json.readValue<PuzzleMoveDto>(
                """
                {"ordinal":0,"ply":0,"uci":"a1a8","telemetry":{"blurCount":1,"hiddenMs":2500,"pointerEvents":40,
                "hoveredBeforeMove":true,"inputKind":"tap","webdriver":false,"platform":"android"}}
                """.trimIndent(),
            )

        assertThat(dto.telemetry?.hiddenMs).isEqualTo(2500L)
        assertThat(violations(dto)).isEmpty()
    }

    @Test
    fun `every input kind and platform the contract names is accepted`() {
        listOf("drag", "tap", "keyboard", "unknown").forEach {
            assertThat(violations(move(telemetry(inputKind = it)))).`as`(it).isEmpty()
        }

        listOf("web", "android", "ios", "macos", "windows", "linux").forEach {
            assertThat(violations(move(telemetry(platform = it)))).`as`(it).isEmpty()
        }
    }

    @Test
    fun `counts outside their range are refused`() {
        assertThat(violations(move(telemetry(blurCount = -1)))).containsExactly("telemetry.blurCount")
        assertThat(violations(move(telemetry(blurCount = 10_001)))).containsExactly("telemetry.blurCount")
        assertThat(violations(move(telemetry(hiddenMs = -5)))).containsExactly("telemetry.hiddenMs")
        assertThat(violations(move(telemetry(hiddenMs = 86_400_001)))).containsExactly("telemetry.hiddenMs")
        assertThat(violations(move(telemetry(pointerEvents = -1)))).containsExactly("telemetry.pointerEvents")
        assertThat(violations(move(telemetry(pointerEvents = 100_001)))).containsExactly("telemetry.pointerEvents")
    }

    @Test
    fun `an input kind or platform outside the contract is refused`() {
        assertThat(violations(move(telemetry(inputKind = "script")))).containsExactly("telemetry.inputKind")
        assertThat(violations(move(telemetry(platform = "freebsd")))).containsExactly("telemetry.platform")
    }
}
