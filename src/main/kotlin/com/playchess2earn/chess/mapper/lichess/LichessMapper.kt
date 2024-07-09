package com.playchess2earn.chess.mapper.lichess

import com.playchess2earn.chess.enums.GameSide
import com.playchess2earn.chess.enums.GameVariant
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
abstract class LichessMapper {
    fun mapToLichessVariant(variant: GameVariant): String {
        return when (variant) {
            GameVariant.ANTICHESS -> "antichess"
            GameVariant.ATOMIC -> "atomic"
            GameVariant.CHESS_960 -> "chess960"
            GameVariant.CLASSIC -> "standard"
            GameVariant.CRAZY_HOUSE -> "crazyhouse"
            GameVariant.HORDE -> "horde"
            GameVariant.KING_OF_HILL -> "kingOfTheHill"
            GameVariant.RACING_KINGS -> "racingKings"
            GameVariant.THREE_CHECK -> "threeCheck"
        }
    }

    fun mapToLichessColor(side: GameSide): String {
        return when (side) {
            GameSide.WHITE -> "white"
            GameSide.BLACK -> "black"
        }
    }

    fun mapToGameSide(color: String): GameSide {
        return when (color) {
            "white" -> GameSide.WHITE
            "black" -> GameSide.BLACK
            else -> GameSide.WHITE
        }
    }
}