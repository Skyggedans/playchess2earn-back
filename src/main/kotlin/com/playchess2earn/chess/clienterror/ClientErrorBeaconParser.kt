package com.playchess2earn.chess.clienterror

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.clienterror.dto.ClientErrorBatchDto
import jakarta.validation.Validator
import org.springframework.stereotype.Component

/**
 * Reads a batch out of a `text/plain` body — what `navigator.sendBeacon` sends.
 *
 * A beacon exists because a page being unloaded cannot keep an XHR alive, and
 * it has to be a simple request: a JSON content type would be preflighted, and
 * the page is in no state to answer a preflight. So the bytes arrive as plain
 * text and are parsed here by hand.
 *
 * Nothing is relaxed in the process. The same [ClientErrorBatchDto] and the
 * same bean-validation annotations decide what is acceptable, so the hand-fed
 * path cannot become the way around the caps the annotated path enforces.
 *
 * A body that cannot be read is dropped rather than refused: the only caller
 * is a page that no longer exists, and a 400 it cannot read would be a
 * different lie than a 204. The endpoint's promise — always 204, learn nothing
 * — is kept either way.
 */
@Component
class ClientErrorBeaconParser(
    private val mapper: ObjectMapper,
    private val validator: Validator,
) {
    fun parse(body: String): ClientErrorBatchDto? =
        runCatching { mapper.readValue(body, ClientErrorBatchDto::class.java) }
            .getOrNull()
            ?.takeIf { validator.validate(it).isEmpty() }
}
