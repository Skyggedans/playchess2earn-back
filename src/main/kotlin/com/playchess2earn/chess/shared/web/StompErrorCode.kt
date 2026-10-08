package com.playchess2earn.chess.shared.web

enum class StompErrorCode {
    GAME_NOT_FOUND,
    GAME_NOT_STARTED,
    MOVE_NOT_VALID,
    NO_PIECE_AT_SQUARE,

    /** The move was sent by the player whose turn it is not. */
    NOT_YOUR_TURN,

    /** The move names a ply the board is not at — a replayed or duplicated frame. */
    MOVE_OUT_OF_ORDER,

    /**
     * The saved game's moves do not replay into a board -- a ply the rules
     * refuse, or a Chess960 round that recorded no start position -- so the
     * move is refused rather than judged on a guessed one (EG-542). Nothing
     * is written; the game needs a repair, not a resend.
     */
    BOARD_NOT_REPLAYABLE,

    /**
     * The accept or the decline names another offer than the one standing: a
     * late copy of an answer, sent before the offer it named was withdrawn,
     * declined or answered and another one made (EG-478). Nothing is written.
     */
    OFFER_MISMATCH,

    /**
     * The command names a round the board is no longer in: a late copy of a
     * command sent before a rematch reopened the board (EG-478). Nothing is
     * written.
     */
    ROUND_MISMATCH,
    OFFER_ALREADY_SENT,
    OFFER_SENT_TO_SELF,
    USER_NOT_IN_GAME,
    UNABLE_TO_CANCEL_GAME,
    UNABLE_TO_CONFIRM_OFFER,
    UNABLE_TO_REVERT_MOVE,

    /** The board has no clock to credit, or the game is already over. */
    UNABLE_TO_ADD_TIME,

    /**
     * The command was computed from a board another write has since replaced
     * -- the other player, a timer sweep or the other replica got there first
     * (an optimistic-lock conflict on the game row). The current frame is
     * republished on the game topic alongside; the client resyncs and may
     * resend. Never retried blindly: the command was decided against a board
     * that is gone.
     */
    GAME_STATE_STALE,

    /**
     * The player who sent the command may not stake what a staked rematch
     * asks of them right now: their balance, a play limit they set, a lock.
     * Sent to that player alone (GR-INTER-16), with the reason in the message.
     */
    STAKE_REFUSED,

    /**
     * The other player may not stake what a staked rematch asks. Sent to the
     * player who sent the command, and says only that — the opponent's balance
     * and limits are not theirs to learn.
     */
    OPPONENT_STAKE_REFUSED,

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

    /**
     * The reply quotes a message a GUILTY CHAT_ABUSE verdict has hidden.
     *
     * Refused rather than posted without the quote: the quote is how the
     * hidden text reached the room again (EG-497), and a reply written to
     * answer that line may read as something else without it. Sent to the
     * sender alone, like every chat refusal.
     */
    CHAT_REPLY_UNAVAILABLE,

    /**
     * The room named cannot be a tournament's: no tournament id is longer than
     * 16 characters. Only a hand-made client gets here — the app posts to rooms
     * it has read — and the refusal keeps the key from the insert, where it
     * used to fail on the room column without a word to the sender (EG-500).
     */
    CHAT_ROOM_UNKNOWN,
}
