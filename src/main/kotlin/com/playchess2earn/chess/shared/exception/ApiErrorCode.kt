package com.playchess2earn.chess.shared.exception

/**
 * Machine-readable reason for a refusal, carried alongside the HTTP status in
 * [ApiExceptionDto.error].
 *
 * The status alone is not enough for the client: a sign-in can fail with 403
 * because the e-mail is unconfirmed or because the account was closed, and
 * those are different screens. Clients switch on THIS, never on [ApiExceptionDto.message]
 * — the message is human copy and is free to change.
 */
enum class ApiErrorCode {
    /** Sign-up: the e-mail already belongs to an account. */
    EMAIL_TAKEN,

    /** Sign-up: the nickname already belongs to an account. */
    NICKNAME_TAKEN,

    /** Sign-in: credentials were correct, but the e-mail was never confirmed. */
    EMAIL_NOT_CONFIRMED,

    /** Sign-in: the account was closed (soft-deleted). */
    ACCOUNT_DISABLED,

    /** The submitted password does not meet the strength policy. */
    WEAK_PASSWORD,

    /** A confirmation or reset token exists but is past its lifetime. */
    TOKEN_EXPIRED,

    /** A confirmation or reset token is unknown, already used, or of the wrong kind. */
    TOKEN_INVALID,

    /** Real-money play is not offered in the caller's region at all. */
    GEO_BLOCKED,

    /** The caller's region may play, but never for money. */
    GEO_FREE_PLAY_ONLY,
}
