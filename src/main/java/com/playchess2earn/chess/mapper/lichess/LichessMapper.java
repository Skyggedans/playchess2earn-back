package com.playchess2earn.chess.mapper.lichess;

import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.enums.GameSide;
import com.playchess2earn.chess.enums.GameVariant;

import chess.variant.Variant;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
public interface LichessMapper {
    default String mapToLichessVariant(GameVariant variant) {
        return switch (variant) {
            case ANTICHESS -> "antichess";
            case ATOMIC -> "atomic";
            case CHESS_960 -> "chess960";
            case CLASSIC -> "standard";
            case CRAZY_HOUSE -> "crazyhouse";
            case HORDE -> "horde";
            case KING_OF_HILL -> "kingOfTheHill";
            case RACING_KINGS -> "racingKings";
            case THREE_CHECK -> "threeCheck";
        };
    }

    default GameVariant mapToGameVariant(Variant variant) {
        return switch (variant.key()) {
            case "antichess" -> GameVariant.ANTICHESS;
            case "atomic" -> GameVariant.ATOMIC;
            case "crazyhouse" -> GameVariant.CRAZY_HOUSE;
            case "chess960" -> GameVariant.CHESS_960;
            case "horde" -> GameVariant.HORDE;
            case "kingOfTheHill" -> GameVariant.KING_OF_HILL;
            case "racingKings" -> GameVariant.RACING_KINGS;
            case "standard" -> GameVariant.CLASSIC;
            case "threeCheck" -> GameVariant.THREE_CHECK;
            default -> GameVariant.CLASSIC;
        };
    }

    default String mapToLichessColor(GameSide side) {
        return switch (side) {
            case WHITE -> "white";
            case BLACK -> "black";
        };
    }

    default GameSide mapToGameSide(String color) {
        return switch (color) {
            case "white" -> GameSide.WHITE;
            case "black" -> GameSide.BLACK;
            default -> GameSide.WHITE;
        };
    }
}