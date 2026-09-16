package com.playchess2earn.chess.shared.security.oauth2

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.web.DefaultRedirectStrategy
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.stereotype.Component
import org.springframework.web.util.UriComponentsBuilder


/**
 * Sends an OAuth sign-in that was refused back to the app, with the reason.
 *
 * Without a failure handler Spring answers the callback with a bare 401, so
 * the popup stays on the API host and the app never learns what happened.
 * This one redirects to the same endpoint a success would have used (see
 * [OAuth2RedirectTargetResolver]) with `?error=<code>`: the code from the
 * `OAuth2Error` when there is one, [OAuth2RefusalCodes.OAUTH_FAILED] for
 * anything else Spring refused. Only ever the code -- the message is human
 * copy, free to change and not for the address bar; it goes to the log.
 */
@Component
class OAuth2AuthenticationFailureHandler(
    private val redirectTargetResolver: OAuth2RedirectTargetResolver,
) : AuthenticationFailureHandler {
    private val log = LoggerFactory.getLogger(javaClass)
    private val redirectStrategy = DefaultRedirectStrategy()

    override fun onAuthenticationFailure(
        request: HttpServletRequest,
        response: HttpServletResponse,
        exception: AuthenticationException,
    ) {
        val code = (exception as? OAuth2AuthenticationException)?.error?.errorCode
            ?: OAuth2RefusalCodes.OAUTH_FAILED

        log.info("OAuth2 sign-in refused with {}: {}", code, exception.message)

        val endpoint = redirectTargetResolver.resolve(request.getParameter("state"))

        if (endpoint == null) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, OAuth2RedirectTargetResolver.NOT_ALLOWED)
            return
        }

        val targetUrl = UriComponentsBuilder.fromUriString(endpoint)
            .queryParam("error", code)
            .build()
            .toUriString()

        redirectStrategy.sendRedirect(request, response, targetUrl)
    }
}
