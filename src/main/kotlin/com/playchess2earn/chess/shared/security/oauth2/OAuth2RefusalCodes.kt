package com.playchess2earn.chess.shared.security.oauth2

/**
 * Codes an OAuth sign-in refusal carries back to the app as `?error=<code>`.
 *
 * Strings rather than [com.playchess2earn.chess.shared.exception.ApiErrorCode]
 * because they ride on an `OAuth2Error`: of everything the security filter
 * chain routes to [OAuth2AuthenticationFailureHandler] (any
 * `AuthenticationException`), an `OAuth2AuthenticationException` is the one
 * that carries a code; a refusal thrown as anything but an
 * `AuthenticationException` from inside the chain is a bare 500 the app never
 * hears about. The Flutter client switches on these verbatim, so they do not
 * change.
 *
 * Not named `OAuth2ErrorCodes` on purpose: Spring has a class of that name in
 * the same domain, and the two would be one import away from each other.
 */
object OAuth2RefusalCodes {
    /**
     * The provider has not verified the address, so it can neither open an
     * account nor be linked to one. Applies to new and existing accounts
     * alike: with an unverified address anyone could claim an existing account
     * by opening a Google account on its e-mail.
     */
    const val EMAIL_NOT_VERIFIED = "EMAIL_NOT_VERIFIED"

    /**
     * The account on this address was closed. The same meaning as
     * `ApiErrorCode.ACCOUNT_DISABLED` on the password path, which reaches it
     * through `UserPrincipal.isEnabled`; the OAuth path never consulted that.
     */
    const val ACCOUNT_DISABLED = "ACCOUNT_DISABLED"

    /** Anything else Spring refused: a bad state, a failed code exchange, a provider error. */
    const val OAUTH_FAILED = "OAUTH_FAILED"
}
