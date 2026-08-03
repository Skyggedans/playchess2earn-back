package com.playchess2earn.chess.tournament

/**
 * Fair-play recording required of players during tournament games.
 *
 * [OFF] records nothing, [OPTIONAL] leaves it to the player (a recorded game
 * carries a fair-play badge), [REQUIRED] means camera, screen and microphone
 * must be granted before a player is paired.
 */
enum class TournamentRecordingMode {
    OFF,
    OPTIONAL,
    REQUIRED,
    ;

    /** Whether the created games should be recordable at all. */
    val recordsGames: Boolean
        get() = this != OFF
}
