package com.playchess2earn.chess.analysis

import com.anthropic.client.AnthropicClient
import com.anthropic.core.http.StreamResponse
import com.anthropic.core.jsonMapper
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.RawMessageStreamEvent
import com.anthropic.services.blocking.MessageService
import com.fasterxml.jackson.databind.JsonNode
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.util.stream.Stream

/**
 * The one class that speaks to the Anthropic SDK (EG-794), against a mocked
 * SDK: what every request carries — the model, adaptive thinking, an explicit
 * effort, the game context closing the cached prefix — and that a refusal is
 * told apart from an answer before any content is read.
 */
class ClaudeClientTest {
    private val sdk = mock(AnthropicClient::class.java)
    private val messages = mock(MessageService::class.java)
    private val json = jsonMapper()
    private val client = ClaudeClient(sdk, AnthropicProperties(enabled = true, apiKey = "key", effort = "low"))

    private val request =
        ClaudeRequest(
            purpose = "coach",
            instructions = "You are the coach.",
            context = "<game>Variant: Antichess</game>",
            turns =
                listOf(
                    ClaudeTurn(ClaudeRole.USER, "Why did I lose?"),
                    ClaudeTurn(ClaudeRole.ASSISTANT, "Because of move 12."),
                    ClaudeTurn(ClaudeRole.USER, "What should I have played?"),
                ),
        )

    @BeforeEach
    fun setUp() {
        given(sdk.messages()).willReturn(messages)
    }

    // Launders a Mockito matcher or captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun message(
        stopReason: String,
        text: String,
    ): Message =
        json.readValue(
            """
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
             "content":[{"type":"text","text":${json.writeValueAsString(text)}}],
             "stop_reason":"$stopReason","stop_sequence":null,
             "usage":{"input_tokens":1200,"output_tokens":80,"cache_read_input_tokens":1100,"cache_creation_input_tokens":0}}
            """.trimIndent(),
            Message::class.java,
        )

    private fun sentBody(): JsonNode {
        val params = ArgumentCaptor.forClass(MessageCreateParams::class.java)

        verify(messages).create(nn(params.capture()))

        return json.readTree(json.writeValueAsString(params.value._body()))
    }

    private fun events(vararg lines: String): StreamResponse<RawMessageStreamEvent> =
        object : StreamResponse<RawMessageStreamEvent> {
            override fun stream(): Stream<RawMessageStreamEvent> =
                lines.map { json.readValue(it, RawMessageStreamEvent::class.java) }.stream()

            override fun close() = Unit
        }

    private fun stream(
        stopReason: String,
        vararg deltas: String,
    ): StreamResponse<RawMessageStreamEvent> =
        events(
            """{"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",""" +
                """"content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":1200,"output_tokens":1,""" +
                """"cache_read_input_tokens":1100,"cache_creation_input_tokens":0}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            *deltas
                .map { """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":${json.writeValueAsString(it)}}}""" }
                .toTypedArray(),
            """{"type":"content_block_stop","index":0}""",
            """{"type":"message_delta","delta":{"stop_reason":"$stopReason","stop_sequence":null},"usage":{"output_tokens":42}}""",
            """{"type":"message_stop"}""",
        )

    @Test
    fun `a request names the model, thinks adaptively and sets its effort`() {
        given(messages.create(nn(any(MessageCreateParams::class.java)))).willReturn(message("end_turn", "Play e5."))

        client.complete(request)

        val body = sentBody()

        assertThat(body["model"].asText()).isEqualTo("claude-opus-5-5")
        assertThat(body["thinking"]["type"].asText()).isEqualTo("adaptive")
        assertThat(body["output_config"]["effort"].asText()).isEqualTo("low")
        assertThat(body["max_tokens"].asLong()).isPositive()
    }

    @Test
    fun `the game context closes the cached prefix and the conversation comes after it`() {
        given(messages.create(nn(any(MessageCreateParams::class.java)))).willReturn(message("end_turn", "Play e5."))

        client.complete(request)

        val body = sentBody()
        val system = body["system"]

        assertThat(system).hasSize(2)
        assertThat(system[0]["text"].asText()).isEqualTo("You are the coach.")
        assertThat(system[0].has("cache_control")).isFalse()
        assertThat(system[1]["text"].asText()).isEqualTo("<game>Variant: Antichess</game>")
        assertThat(system[1]["cache_control"]["type"].asText()).isEqualTo("ephemeral")
        assertThat(body["messages"].map { it["role"].asText() }).containsExactly("user", "assistant", "user")
        assertThat(body["messages"].last()["content"].toString()).contains("What should I have played?")
    }

    @Test
    fun `an answer is its text`() {
        given(messages.create(nn(any(MessageCreateParams::class.java)))).willReturn(message("end_turn", "  Play e5.  "))

        assertThat(client.complete(request)).isEqualTo(ClaudeReply.Answer("Play e5."))
    }

    @Test
    fun `a refusal is told as one, whatever text came with it`() {
        given(messages.create(nn(any(MessageCreateParams::class.java)))).willReturn(message("refusal", "Here is how to"))

        assertThat(client.complete(request)).isEqualTo(ClaudeReply.Refused)
    }

    @Test
    fun `an empty answer is a failure, not a blank recap`() {
        given(messages.create(nn(any(MessageCreateParams::class.java)))).willReturn(message("end_turn", "   "))

        assertThatThrownBy { client.complete(request) }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `a stream hands on every text delta in order and returns the whole answer`() {
        given(messages.createStreaming(nn(any(MessageCreateParams::class.java)))).willReturn(stream("end_turn", "Play ", "e5", "."))
        val seen = mutableListOf<String>()

        val reply = client.stream(request) { seen += it }

        assertThat(seen).containsExactly("Play ", "e5", ".")
        assertThat(reply).isEqualTo(ClaudeReply.Answer("Play e5."))
    }

    @Test
    fun `a stream that ends in a refusal is a refusal, though its text was handed on`() {
        given(messages.createStreaming(nn(any(MessageCreateParams::class.java)))).willReturn(stream("refusal", "I will "))
        val seen = mutableListOf<String>()

        val reply = client.stream(request) { seen += it }

        assertThat(seen).containsExactly("I will ")
        assertThat(reply).isEqualTo(ClaudeReply.Refused)
    }
}
