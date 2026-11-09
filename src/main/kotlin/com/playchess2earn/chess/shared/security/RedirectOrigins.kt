package com.playchess2earn.chess.shared.security

import java.net.URI


/**
 * Whether [url] may receive what a sign-in hands back: its origin -- scheme,
 * host and port -- is one of [allowedOrigins] exactly (EG-697).
 *
 * The port counts. Comparing scheme and host alone let `http://localhost`
 * stand for every port on the victim's machine, so a crafted sign-in link
 * handed their tokens to whichever local process it named. An entry may end
 * in `:*` to take any port of its host -- the dev profile does that for
 * localhost, where a Flutter web run picks its own; nothing in production
 * may. A URL carrying user info is refused outright.
 */
fun isAllowedRedirectOrigin(
    url: String,
    allowedOrigins: Collection<String>,
): Boolean {
    val target = runCatching { URI(url) }.getOrNull() ?: return false

    if (target.scheme == null || target.host == null || target.rawUserInfo != null) return false

    return allowedOrigins.any { origin -> sameOrigin(target, origin) }
}

private fun sameOrigin(
    target: URI,
    origin: String,
): Boolean {
    val anyPort = origin.endsWith(ANY_PORT)
    val allowed = runCatching { URI(origin.removeSuffix(ANY_PORT)) }.getOrNull() ?: return false

    return target.scheme.equals(allowed.scheme, ignoreCase = true) &&
        target.host.equals(allowed.host, ignoreCase = true) &&
        (anyPort || effectivePort(target) == effectivePort(allowed))
}

/** The port a browser would connect to: the explicit one, else the scheme's default. */
private fun effectivePort(uri: URI): Int =
    when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }

private const val ANY_PORT = ":*"
