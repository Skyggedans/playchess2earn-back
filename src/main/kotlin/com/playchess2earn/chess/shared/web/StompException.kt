package com.playchess2earn.chess.shared.web

abstract class StompException(
    val code: StompErrorCode,
    message: String,
) : RuntimeException(message) {
    /** The topic of the thing that refused — a game, a chat room. */
    abstract val destination: String

    /**
     * Where the refusal is actually published.
     *
     * The room's companion error topic by default: every client that reads a
     * destination is auto-subscribed to `<destination>/errors`. A subclass
     * overrides this when the refusal is one person's business rather than the
     * room's — an arena would otherwise show one member's rejection to the
     * whole audience.
     *
     * The suffix is appended here, once. Subclasses used to bake `/errors` into
     * [destination] as well, so every error was published one segment deeper
     * than any client subscribes and none was ever delivered.
     */
    open val errorDestination: String
        get() = "$destination/errors"

    /**
     * Where the refusal of a command sent by [senderId] is published, or null
     * when there is nobody to tell. [errorDestination] unless a subclass knows
     * better: a game refusal is the sender's business alone (`GameException`).
     */
    open fun errorDestinationFor(senderId: Long?): String? = errorDestination
}
