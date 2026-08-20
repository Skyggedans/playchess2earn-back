package com.playchess2earn.chess.shared.util

import jakarta.servlet.http.HttpServletRequest

object ClientIpUtil {
    /** `auth_sessions.ip_address` is 45 characters — enough for IPv6. */
    const val MAX_IP = 45

    /**
     * Best-effort client IP: the first hop of `X-Forwarded-For` (Traefik sits in
     * front) else the socket address.
     *
     * UNTRUSTED and spoofable — the header is client-supplied and the proxy in
     * front appends rather than overwrites. Fine for a display label, for a rate
     * limit, and as a hint about which screen to show. NOT a basis for any
     * decision that has to survive a determined caller.
     */
    fun resolve(request: HttpServletRequest): String? =
        (
            request
                .getHeader("X-Forwarded-For")
                ?.substringBefore(',')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: request.remoteAddr
        )?.take(MAX_IP)
}
