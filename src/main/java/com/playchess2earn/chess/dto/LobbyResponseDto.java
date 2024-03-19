package com.playchess2earn.chess.dto;

import lombok.Builder;
import lombok.Data;
import org.springframework.data.domain.Page;

@Data
@Builder
public class LobbyResponseDto {

    private String topicFilterName;

    private Page<LobbyGameDto> page;

}
