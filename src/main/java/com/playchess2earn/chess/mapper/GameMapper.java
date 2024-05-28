package com.playchess2earn.chess.mapper;

import org.mapstruct.AfterMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.MappingTarget;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.dto.stomp.StompGameDto;
import com.playchess2earn.chess.dto.stomp.StompGameShortDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.enums.GameSide;
import com.playchess2earn.chess.enums.GameTimeLimit;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE, uses = {
        LobbyMapper.class, GameMoveMapper.class })
public interface GameMapper {

    @Mapping(target = "whitePlayerTime", ignore = true)
    @Mapping(target = "blackPlayerTime", ignore = true)
    StompGameDto mapToStompDto(Game game);

    StompGameShortDto mapToStompShortDto(StompGameDto dto);

    Game mapToEntity(StompGameDto dto);

    @AfterMapping
    default void calculateRemainingTimes(Game game, @MappingTarget StompGameDto dto) {
        dto.setWhitePlayerTime(game.getWhitePlayerTime());
        dto.setBlackPlayerTime(game.getBlackPlayerTime());

        if (game.getTimeLimit().equals(GameTimeLimit.LIMITED) && game.getStatus().isInProgress()
                && game.getMoves().size() > 1) {
            var currentTime = System.currentTimeMillis();
            var lastMove = game.getLastMove();
            var difference = Long.valueOf(currentTime - lastMove.getTime()).intValue();

            if (game.getCurrentSide().equals(GameSide.WHITE)) {
                if (game.getWhitePlayerTime() > difference) {
                    dto.setWhitePlayerTime(game.getWhitePlayerTime() - difference);
                }

                dto.setBlackPlayerTime(game.getBlackPlayerTime());
            } else {
                if (game.getBlackPlayerTime() > difference) {
                    dto.setBlackPlayerTime(game.getBlackPlayerTime() - difference);
                }

                dto.setWhitePlayerTime(game.getWhitePlayerTime());
            }
        }
    }

}
