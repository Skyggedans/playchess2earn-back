package com.playchess2earn.chess.mapper;

import org.mapstruct.AfterMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.MappingTarget;
import org.mapstruct.ReportingPolicy;

import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.dto.GameDto;
import com.playchess2earn.chess.dto.GameShortDto;
import com.playchess2earn.chess.entity.Game;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.enums.GameTimeLimit;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE, uses = {
        LobbyMapper.class, GameMoveMapper.class })
public interface GameMapper {

    @Mapping(target = "whitePlayerTime", ignore = true)
    @Mapping(target = "blackPlayerTime", ignore = true)
    @Mapping(source = "lobby", target = "lobby", qualifiedByName = "checkOnlinePlayers")
    @Mapping(source = "moves", target = "moves")
    GameDto mapToDto(Game game);

    Game mapToGame(GameDto dto);

    // @Mapping(target = "whitePlayerTime", ignore = true)
    // @Mapping(target = "blackPlayerTime", ignore = true)
    GameShortDto mapToShort(GameDto dto);

    @AfterMapping
    default void calculateRemainingTimes(Game game, @MappingTarget GameDto dto) {
        dto.setWhitePlayerTime(game.getWhitePlayerTime());
        dto.setBlackPlayerTime(game.getBlackPlayerTime());

        if (game.getTimeLimit().equals(GameTimeLimit.LIMITED) && game.getStatus().isInProgress()
                && game.getMoves().size() > 1) {
            final long currentTime = System.currentTimeMillis();
            final GameMove lastMove = game.getLastMove();
            final int difference = Long.valueOf(currentTime - lastMove.getTime()).intValue();

            if (game.getCurrentSide().equals(Side.WHITE)) {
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
