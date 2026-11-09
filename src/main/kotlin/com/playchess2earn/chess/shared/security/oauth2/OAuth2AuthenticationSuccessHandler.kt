package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.Authentication
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler
import org.springframework.stereotype.Component
import org.springframework.web.util.UriComponentsBuilder


/**
 * Hands a signed-in user back to the app with a fresh token pair in the
 * fragment of the endpoint its `state` names.
 *
 * Runs inside the security filter chain, so nothing here throws for a bad
 * request: a state that resolves to nowhere safe is answered with a 400 on
 * the response (see [OAuth2RedirectTargetResolver]), which used to be an
 * `ApiException` and therefore a 500.
 */
@Component
class OAuth2AuthenticationSuccessHandler(
    private val redirectTargetResolver: OAuth2RedirectTargetResolver,
    private val jwtProvider: JwtProvider,
    private val sessionService: SessionService,
) : SimpleUrlAuthenticationSuccessHandler() {
    override fun onAuthenticationSuccess(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        // Resolved before anything is minted, so a refused target leaves no
        // orphan session row behind.
        val endpoint = redirectTargetResolver.resolve(request.getParameter("state"))

        if (endpoint == null) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, OAuth2RedirectTargetResolver.NOT_ALLOWED)
            return
        }

        val userId = (authentication.principal as UserPrincipal).id

        if (userId == null) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "User must be authenticated")
            return
        }

        // Browser redirect — no X-Device-Name header; the session's device label
        // is derived client-side from the stored User-Agent instead.
        val sessionId =
            try {
                sessionService.create(userId, request)
            } catch (refusal: CodedApiException) {
                // A closed account (EG-540). `CustomOAuth2UserService` refuses it
                // first, so this is the backstop: sent back like any refused
                // sign-in, never thrown out of the filter chain as a 500.
                if (refusal.code != ApiErrorCode.ACCOUNT_DISABLED) throw refusal

                val refusedUrl =
                    UriComponentsBuilder
                        .fromUriString(endpoint)
                        .queryParam("error", OAuth2RefusalCodes.ACCOUNT_DISABLED)
                        .build()
                        .toUriString()

                redirectStrategy.sendRedirect(request, response, refusedUrl)

                return
            }

        val accessToken = jwtProvider.createAccessToken(authentication, sessionId)
        val refreshToken = jwtProvider.createRefreshToken(sessionId)

        // In the fragment (EG-694): it never reaches a server, so the tokens
        // stay out of the app host's access log and out of any Referer the
        // callback page sends. The query only for a device whose listener
        // cannot see a fragment.
        val tokens = "accessToken=$accessToken&refreshToken=$refreshToken"
        val targetUrl =
            if (redirectTargetResolver.tokensInQuery(endpoint)) {
                UriComponentsBuilder
                    .fromUriString(endpoint)
                    .queryParam("accessToken", accessToken)
                    .queryParam("refreshToken", refreshToken)
                    .build()
                    .toUriString()
            } else {
                UriComponentsBuilder.fromUriString(endpoint).fragment(tokens).build().toUriString()
            }

        clearAuthenticationAttributes(request)
        redirectStrategy.sendRedirect(request, response, targetUrl)
    }
}
