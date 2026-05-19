package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.data.domain.Page


@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyResponseDto(
    @param:JsonProperty("topicFilterName")
    val topicFilterName: String,

    @param:JsonProperty("page")
    val page: Page<LobbyGameDto>,
)