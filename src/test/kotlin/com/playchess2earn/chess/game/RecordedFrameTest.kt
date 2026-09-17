package com.playchess2earn.chess.game

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The one line every recorded or synthesized game frame is written as.
 *
 * The payload is the bytes that left the broker, embedded as they are: a
 * fixture is only worth having if it shows the client exactly what the server
 * sent, and re-serialising through a mapper would quietly normalise the very
 * quirks (a repeated `lm`, an absent key) the fixtures exist to preserve.
 */
class RecordedFrameTest {
    private val payload = """{"id":"9je9uqI5","lm":{"s":"Qxf3+","u":"d5f3","n":18},"s":"PROGRESS","c":"WHITE"}"""

    private val frame =
        RecordedFrame(
            t = 1789573095480,
            node = "pc2e-1",
            dest = "/topic/game/9je9uqI5",
            frame = payload,
        )

    @Test
    fun `the payload is embedded verbatim, never re-serialised`() {
        val line = frame.toJsonLine()

        assertThat(line).contains(payload)
        assertThat(line).doesNotContain("\n")
    }

    @Test
    fun `the line is itself valid JSON with the envelope fields`() {
        val tree = jacksonObjectMapper().readTree(frame.toJsonLine())

        assertThat(tree["t"].asLong()).isEqualTo(1789573095480)
        assertThat(tree["node"].asText()).isEqualTo("pc2e-1")
        assertThat(tree["dest"].asText()).isEqualTo("/topic/game/9je9uqI5")
        assertThat(tree["frame"]["lm"]["n"].asInt()).isEqualTo(18)
    }

    @Test
    fun `a frame without a node leaves the key out rather than writing null`() {
        val line = frame.copy(node = null).toJsonLine()

        assertThat(line).doesNotContain("node")
    }

    @Test
    fun `a line parses back to the frame it was written from`() {
        val parsed = RecordedFrame.parse(frame.toJsonLine())

        assertThat(parsed.t).isEqualTo(frame.t)
        assertThat(parsed.node).isEqualTo(frame.node)
        assertThat(parsed.dest).isEqualTo(frame.dest)
        assertThat(jacksonObjectMapper().readTree(parsed.frame))
            .isEqualTo(jacksonObjectMapper().readTree(payload))
    }

    @Test
    fun `the envelope escapes what it writes itself`() {
        val odd = frame.copy(dest = "/topic/game/a\"b", node = "n\\1")

        val tree = jacksonObjectMapper().readTree(odd.toJsonLine())

        assertThat(tree["dest"].asText()).isEqualTo("/topic/game/a\"b")
        assertThat(tree["node"].asText()).isEqualTo("n\\1")
    }

    @Test
    fun `the game id is the last segment of the destination`() {
        assertThat(frame.gameId).isEqualTo("9je9uqI5")
        assertThat(frame.copy(dest = "/topic/game/9je9uqI5/errors").gameId).isEqualTo("9je9uqI5")
        assertThat(frame.isError).isFalse()
        assertThat(frame.copy(dest = "/topic/game/9je9uqI5/errors").isError).isTrue()
    }

    @Test
    fun `a line that is not a frame is refused`() {
        assertThatThrownBy { RecordedFrame.parse("""{"t":1}""") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
