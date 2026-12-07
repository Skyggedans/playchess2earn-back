package com.playchess2earn.chess.shared.exception

import com.fasterxml.jackson.annotation.JsonInclude

/**
 * The body of every 4xx this application produces.
 *
 * [code] is the HTTP status repeated for convenience; [error] is the
 * machine-readable reason and is the field clients should branch on. [error] is
 * null wherever no [ApiErrorCode] applies, which keeps every existing response
 * shape byte-compatible.
 */
class ApiExceptionDto(
    val code: Int,
    val message: String,
    val fieldErrors: List<String>?,
    val error: String? = null,
    /** See [CodedApiException.gameId]; left out of the body when null. */
    @get:JsonInclude(JsonInclude.Include.NON_NULL)
    val gameId: String? = null,
) {
    constructor(code: Int, message: String) : this(code, message, null, null)

    constructor(code: Int, message: String, error: ApiErrorCode) : this(code, message, null, error.name)
}
