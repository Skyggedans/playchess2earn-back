package com.playchess2earn.chess.enums

enum class GameSide {
    WHITE,
    BLACK;

    fun negate(): GameSide = if (this == WHITE) BLACK else WHITE
}