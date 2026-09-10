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

    /** The board has no clock to credit, or the game is already over. */
    UNABLE_TO_ADD_TIME,

    // Chat flood control and moderation. The client renders its own copy from
    // the code, so these names are part of the contract.
    CHAT_MESSAGE_EMPTY,
    CHAT_MESSAGE_TOO_LONG,
    CHAT_RATE_LIMITED,
    CHAT_MUTED,

    /**
     * The recipient's `messagePolicy` does not admit the sender.
     *
     * Refused over the same private error topic every other chat refusal uses,
     * so the composer's existing banner picks it up with no new plumbing.
     */
    CHAT_DM_NOT_ALLOWED,
}
