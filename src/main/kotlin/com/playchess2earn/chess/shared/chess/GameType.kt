package com.playchess2earn.chess.shared.chess


/**
 * Where a game came from. [TOURNAMENT] games are created by the arena pairer
 * rather than by a player, carry no stake of their own, and are rated on the
 * strength of that origin rather than on a bet.
 */
enum class GameType {
    PUBLIC, CHALLENGE, TOURNAMENT
}
