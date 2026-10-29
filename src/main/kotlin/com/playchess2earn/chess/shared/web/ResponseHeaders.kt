package com.playchess2earn.chess.shared.web

/**
 * Response headers this API sets itself, and which therefore have to be named
 * in the CORS configuration.
 *
 * A browser hands a cross-origin response's headers to the page only for the
 * handful CORS safelists plus whatever `Access-Control-Expose-Headers` names,
 * so a header set on a response and listed nowhere else simply does not exist
 * as far as the web client is concerned — and it fails that way silently, with
 * the header plainly visible in the network tab. Adding one here and reading
 * [EXPOSED] from `WebSecurityConfig` is what keeps the two in step.
 *
 * `allowCredentials` is on, so the list cannot be a `*`: it has to be these
 * names.
 */
object ResponseHeaders {
    /** Whether a brand's statement export stopped at its ceiling (EG-633). */
    const val STATEMENT_TRUNCATED = "X-Statement-Truncated"

    /** Every header above, for `CorsConfiguration.exposedHeaders`. */
    val EXPOSED = listOf(STATEMENT_TRUNCATED)
}
