package com.playchess2earn.chess.player.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.data.domain.Page


@JsonInclude(JsonInclude.Include.NON_NULL)
data class PlayersResponseDto(
    @param:JsonProperty("page")
    val page: Page<PlayerDto>,
)
