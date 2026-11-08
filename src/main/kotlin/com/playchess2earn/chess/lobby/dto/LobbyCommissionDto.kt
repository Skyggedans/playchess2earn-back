package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import java.math.BigDecimal


@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyCommissionDto(
    @param:JsonProperty("id")
    val id: String,

    /**
     * The amount ADDED to the game's standing bid — never the new total.
     *
     * The floor is what keeps this from running backwards. A negative amount
     * used to pass every check: `hasMoneyOnBalance` compares `availableAmount >=
     * amount`, which any balance clears against a negative, and `reserve` then
     * subtracts it — crediting the caller and lowering their own game's bid.
     * Zero is refused too: it moves no money and changes no rank, but still
     * writes the row and broadcasts a position update.
     *
     * Whole cents only, for the same reason as the bet (EG-692).
     */
    @param:JsonProperty("commission")
    @field:DecimalMin(value = "0.01", message = "")
    @field:Digits(integer = 16, fraction = 2)
    val commission: BigDecimal,
)
