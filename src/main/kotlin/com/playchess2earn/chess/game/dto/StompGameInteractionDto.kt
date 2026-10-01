package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.game.GameAction
import com.playchess2earn.chess.game.GameInteraction

/**
 * A board command off `/app/game/{id}/interaction`.
 *
 * `ignoreUnknown` because the STOMP converter reads this with the primary
 * `ObjectMapper`, which is hand-built: a key this class does not declare would
 * fail the conversion, and a failed conversion drops the command with no error
 * frame. A client a field ahead of the server must still be heard.
 */
@JsonTypeName("StompGameInteractionDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
data class StompGameInteractionDto(
    @param:JsonProperty(value = "a")
    val action: GameAction,
    @param:JsonProperty(value = "i")
    val interaction: GameInteraction,
    /**
     * The offer an accept or a decline answers, as the frame named it (EG-478);
     * an answer naming another offer than the one standing is refused. Null —
     * what a client that sends none arrives as — is not checked.
     */
    @param:JsonProperty(value = "oid")
    val offerId: String? = null,
    /**
     * The round the command was sent in, as the frame named it (EG-478); a
     * command for a round the board has left is refused. Zero — the default,
     * and what a client that sends none arrives as — is not checked.
     */
    @param:JsonProperty(value = "rn")
    val roundNumber: Int = 0,
)
