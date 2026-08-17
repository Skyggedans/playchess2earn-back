package com.playchess2earn.chess.shared.web

enum class StompErrorCode {
    GAME_NOT_FOUND,
    GAME_NOT_STARTED,
    MOVE_NOT_VALID,
    NO_PIECE_AT_SQUARE,
    OFFER_ALREADY_SENT,
    OFFER_SENT_TO_SELF,
    USER_NOT_IN_GAME,
    UNABLE_TO_CANCEL_GAME,
    UNABLE_TO_CONFIRM_OFFER,
    UNABLE_TO_REVERT_MOVE,

    // Chat flood control and moderation. The client renders its own copy from
    // the code, so these names are part of the contract.
    CHAT_MESSAGE_EMPTY,
    CHAT_MESSAGE_TOO_LONG,
    CHAT_RATE_LIMITED,
    CHAT_MUTED,
}
