package com.playchess2earn.chess.analysis

import com.anthropic.client.AnthropicClient
import com.anthropic.helpers.MessageAccumulator
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.ThinkingConfigAdaptive
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Component

/** Who said a turn of a conversation with Claude. */
enum class ClaudeRole { USER, ASSISTANT }

data class ClaudeTurn(
    val role: ClaudeRole,
    val text: String,
)

/**
 * One call: [instructions] and [context] are the system prompt, [turns] the
 * conversation after it.
 *
 * The two system blocks are ordered by how long they stay the same:
 * [instructions] never changes, [context] is one game round's and closes the
 * cached prefix, so a recap and every coach question about the same round
 * read it from the cache. Anything that changes per call — the language, the
 * question — belongs in [turns].
 */
data class ClaudeRequest(
    /** What the call is for, on the usage log line: `recap` or `coach`. */
    val purpose: String,
    val instructions: String,
    val context: String,
    val turns: List<ClaudeTurn>,
)

sealed interface ClaudeReply {
    data class Answer(
        val text: String,
    ) : ClaudeReply

    /** The model declined (`stop_reason: refusal`); whatever it streamed is not an answer. */
    data object Refused : ClaudeReply
}

/**
 * The one place the Anthropic SDK is called (EG-794).
 *
 * Every call runs on adaptive thinking — the only mode the default model takes
 * — at the configured effort, and logs what it used, cache reads included.
 * Throws whatever the SDK throws; a refusal is a [ClaudeReply.Refused], never
 * an exception.
 *
 * The SDK client is injected lazily: it is built on the first call, so a
 * replica with Claude switched off — and every test context — never builds
 * one, its HTTP pool or its JSON mapper.
 */
@Component
class ClaudeClient(
    @param:Lazy private val sdk: AnthropicClient,
    private val properties: AnthropicProperties,
) {
    private val log = LoggerFactory.getLogger(ClaudeClient::class.java)

    /** The whole reply at once. */
    fun complete(request: ClaudeRequest): ClaudeReply {
        val message = sdk.messages().create(params(request))

        logUsage(request.purpose, message)

        return reply(message)
    }

    /**
     * The reply as it is written: each text delta goes to [onText] on the
     * calling thread, and the return value is the whole of it. A refusal can
     * arrive after some text has been handed on; the caller is the one who
     * tells its own client to drop it.
     */
    fun stream(
        request: ClaudeRequest,
        onText: (String) -> Unit,
    ): ClaudeReply {
        val accumulator = MessageAccumulator.create()

        sdk.messages().createStreaming(params(request)).use { response ->
            response.stream().forEach { event ->
                val _ = accumulator.accumulate(event)

                event
                    .contentBlockDelta()
                    .flatMap { it.delta().text() }
                    .ifPresent { onText(it.text()) }
            }
        }

        val message = accumulator.message()

        logUsage(request.purpose, message)

        return reply(message)
    }

    private fun params(request: ClaudeRequest): MessageCreateParams {
        val builder =
            MessageCreateParams
                .builder()
                .model(properties.model)
                .maxTokens(properties.maxTokens)
                .thinking(ThinkingConfigAdaptive.builder().build())
                .outputConfig(
                    OutputConfig
                        .builder()
                        .effort(OutputConfig.Effort.of(properties.effort.lowercase()))
                        .build(),
                ).systemOfTextBlockParams(
                    listOf(
                        TextBlockParam.builder().text(request.instructions).build(),
                        TextBlockParam
                            .builder()
                            .text(request.context)
                            .cacheControl(CacheControlEphemeral.builder().build())
                            .build(),
                    ),
                )

        return request.turns
            .fold(builder) { next, turn ->
                when (turn.role) {
                    ClaudeRole.USER -> next.addUserMessage(turn.text)
                    ClaudeRole.ASSISTANT -> next.addAssistantMessage(turn.text)
                }
            }.build()
    }

    /** Refusal first: the content of a refused message is not read at all. */
    private fun reply(message: Message): ClaudeReply {
        if (message.stopReason().orElse(null) == StopReason.REFUSAL) {
            return ClaudeReply.Refused
        }

        val text =
            message
                .content()
                .mapNotNull { block -> block.text().orElse(null)?.text() }
                .joinToString("")
                .trim()

        check(text.isNotEmpty()) { "Claude returned no text (stop reason ${message.stopReason().orElse(null)})" }

        return ClaudeReply.Answer(text)
    }

    private fun logUsage(
        purpose: String,
        message: Message,
    ) {
        val usage = message.usage()

        log.info(
            "Claude {} call on {}: {} input, {} output, {} cache read, {} cache write tokens, stop {}",
            purpose,
            properties.model,
            usage.inputTokens(),
            usage.outputTokens(),
            usage.cacheReadInputTokens().orElse(0L),
            usage.cacheCreationInputTokens().orElse(0L),
            message.stopReason().orElse(null),
        )
    }
}
