package com.playchess2earn.chess.shared.exception

import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode

/**
 * An [ApiException] that also carries a machine-readable [code], so the client
 * can tell apart two refusals that share a status.
 *
 * Use this instead of a bare [ApiException] whenever the caller has to BRANCH on
 * the reason rather than merely display it.
 */
class CodedApiException(
    status: HttpStatusCode,
    val code: ApiErrorCode,
    message: String,
) : ApiException(status, message) {
    companion object {
        /**
         * A closed (soft-deleted) account asked for a session or a token: the
         * password path's own answer, 403 [ApiErrorCode.ACCOUNT_DISABLED], on
         * every path (EG-540).
         */
        fun accountClosed() = CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.ACCOUNT_DISABLED, "This account has been closed")
    }
}
