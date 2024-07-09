package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.data.domain.Page

@JsonInclude(JsonInclude.Include.NON_NULL)
data class LobbyResponseDto(
    @JsonProperty("topicFilterName")
    val topicFilterName: String,

    @JsonProperty("page")
    val page: Page<LobbyGameDto>,
)