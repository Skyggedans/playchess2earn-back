package com.playchess2earn.chess.game

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper

/**
 * One frame of `/topic/game/{id}` as it left the broker.
 *
 * The contract between the recorder (which captures live frames), the
 * generator (which synthesises the frames the server would have sent for a
 * stored game) and the client's replay tests — see `docs/frames.md`. Written
 * as one JSON line each:
 *
 * ```
 * {"t":1789573095480,"node":"pc2e-1","dest":"/topic/game/9je9uqI5","frame":{…}}
 * ```
 *
 * [frame] is the payload's own JSON, embedded verbatim: a fixture is only
 * worth having if it shows the client exactly what the server sent, and
 * re-serialising through a mapper would normalise away the quirks (a repeated
 * `lm`, an absent key) the fixtures exist to preserve. The envelope carries
 * nothing the recorder would have to parse the payload for.
 */
data class RecordedFrame(
    /** Epoch millis on the server at publication. */
    val t: Long,
    /** The replica that published it (`HOSTNAME`); two replicas share one list. */
    val node: String?,
    /** `/topic/game/{id}` or `/topic/game/{id}/errors`. */
    val dest: String,
    /** The payload, as UTF-8 JSON text, exactly as sent. */
    val frame: String,
) {
    val gameId: String
        get() = dest.removeSuffix(ERRORS_SUFFIX).substringAfterLast('/')

    val isError: Boolean
        get() = dest.endsWith(ERRORS_SUFFIX)

    fun toJsonLine(): String =
        buildString {
            append("{\"t\":").append(t)
            node?.let { append(",\"node\":").append(quote(it)) }
            append(",\"dest\":").append(quote(dest))
            append(",\"frame\":").append(frame)
            append('}')
        }

    companion object {
        const val ERRORS_SUFFIX = "/errors"

        private val mapper: ObjectMapper = jacksonObjectMapper()

        /** A JSON string literal for [value]; the payload never passes through here. */
        private fun quote(value: String): String = mapper.writeValueAsString(value)

        fun parse(line: String): RecordedFrame {
            val tree = mapper.readTree(line)
            val t = tree["t"]
            val dest = tree["dest"]
            val frame = tree["frame"]

            require(t != null && t.isNumber && dest != null && dest.isTextual && frame != null && frame.isObject) {
                "not a recorded frame: $line"
            }

            return RecordedFrame(
                t = t.asLong(),
                node = tree["node"]?.takeIf { it.isTextual }?.asText(),
                dest = dest.asText(),
                frame = frame.toString(),
            )
        }
    }
}
