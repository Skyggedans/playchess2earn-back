package com.playchess2earn.chess.chat

/**
 * Which room a message belongs to.
 *
 * The room *key* is [ChatMessage.lobbyGameId] — a plain string, not a foreign
 * key — so this is what says whether that string is a game id or a tournament
 * id. [SYSTEM] is shown in every room alongside its own type.
 */
enum class ChatMessageType {
    PRIVATE,
    IN_GAME,
    SPECTATOR,
    SYSTEM,

    /** The arena-wide room on a tournament page. */
    TOURNAMENT,
}
