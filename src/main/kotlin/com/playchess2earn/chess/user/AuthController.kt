package com.playchess2earn.chess.user

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationFilter
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.user.dto.LoginDto
import com.playchess2earn.chess.user.dto.LogoutDto
import com.playchess2earn.chess.user.dto.TokenDto
import com.playchess2earn.chess.user.dto.UserCreateDto
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.AuthenticationException
import org.springframework.web.bind.annotation.*


@RestController
@RequestMapping("/auth")
class AuthController(
    private val authenticationManager: AuthenticationManager,
    private val userService: UserService,
    private val jwtProvider: JwtProvider,
    private val sessionService: SessionService,
    private val authRateLimiter: AuthRateLimiter,
) {
    @PostMapping("/login")
    fun login(@RequestBody login: LoginDto, request: HttpServletRequest): TokenDto {
        // Before the password is looked at: an account that has failed too
        // often lately is refused whatever is sent this time (EG-695).
        authRateLimiter.checkLogin(clientIp(request), login.username)

        val authentication =
            try {
                authenticationManager.authenticate(UsernamePasswordAuthenticationToken(login.username, login.password))
            } catch (refused: AuthenticationException) {
                authRateLimiter.recordLoginFailure(login.username)

                throw refused
            }

        authRateLimiter.clearLoginFailures(login.username)

        val user = userService.getAuthenticatedUser(authentication)

        // After authentication on purpose. Answering "confirm your e-mail" to
        // anyone who merely NAMES an address would turn this into a registration
        // oracle; behind a correct password it tells the caller nothing they did
        // not already know, and it is the only way the client can offer the
        // "resend the link" button instead of a flat "wrong password".
        if (user.emailConfirmedAt == null) {
            throw CodedApiException(
                HttpStatus.FORBIDDEN,
                ApiErrorCode.EMAIL_NOT_CONFIRMED,
                "Confirm your e-mail address to sign in",
            )
        }

        val userId = user.id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
        val sessionId = sessionService.create(userId, request)
        val accessToken = jwtProvider.createAccessToken(authentication, sessionId)
        val refreshToken = jwtProvider.createRefreshToken(sessionId)

        return TokenDto(accessToken, refreshToken)
    }

    @PostMapping("/signup")
    fun signup(
        @Valid @RequestBody createDto: UserCreateDto,
        request: HttpServletRequest,
    ) {
        authRateLimiter.checkSignup(clientIp(request))
        userService.create(createDto)
    }

    @GetMapping("/token")
    fun getToken(
        @RequestParam accessToken: String, @RequestParam refreshToken: String,
    ): TokenDto = TokenDto(accessToken, refreshToken)

    @PostMapping(value = ["/token"])
    fun refreshToken(@RequestBody tokenDto: TokenDto, request: HttpServletRequest): TokenDto =
        userService.updateRefreshToken(tokenDto, request)

    /**
     * Signs out: ends the auth session the caller's tokens name (EG-538). Until
     * then the client only forgot its tokens, and a copy of them kept working.
     *
     * A session is named by a token that is still good -- correctly signed and
     * not expired: the Bearer the filter let through ([currentSid]), or the
     * access or refresh token in the body. Usually the refresh token, the one
     * that outlives the other. An expired token names nothing: without a live
     * refresh token it can do nothing any more, and honouring it would let
     * anybody holding an old leaked access token sign its owner out.
     *
     * 204 whatever was sent -- a session revoked already, an unknown one, no
     * token at all: each is signed out. Never a 401, so a client has no reason
     * to refresh around a sign-out.
     */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(
        @RequestBody(required = false) logout: LogoutDto?,
        @RequestAttribute(name = JwtAuthenticationFilter.CURRENT_SESSION_ID_ATTRIBUTE, required = false)
        currentSid: String?,
    ) {
        val named =
            listOfNotNull(logout?.accessToken, logout?.refreshToken)
                .filter { it.isNotBlank() && jwtProvider.isLive(it) }
                .mapNotNull(jwtProvider::sessionIdOf)

        sessionService.end((listOfNotNull(currentSid) + named).toSet())
    }

    private fun clientIp(request: HttpServletRequest): String = ClientIpUtil.resolve(request) ?: "unknown"
}
