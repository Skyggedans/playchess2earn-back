package com.playchess2earn.chess.user

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.LoginDto
import com.playchess2earn.chess.user.dto.TokenDto
import com.playchess2earn.chess.user.dto.UserCreateDto
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.web.bind.annotation.*


@RestController
@RequestMapping("/auth")
class AuthController(
    private val authenticationManager: AuthenticationManager,
    private val userService: UserService,
    private val jwtProvider: JwtProvider,
    private val sessionService: SessionService,
) {
    @PostMapping("/login")
    fun login(@RequestBody login: LoginDto, request: HttpServletRequest): TokenDto {
        val authentication =
            authenticationManager.authenticate(UsernamePasswordAuthenticationToken(login.username, login.password))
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
    ) {
        userService.create(createDto)
    }

    @GetMapping("/token")
    fun getToken(
        @RequestParam accessToken: String, @RequestParam refreshToken: String,
    ): TokenDto = TokenDto(accessToken, refreshToken)

    @PostMapping(value = ["/token"])
    fun refreshToken(@RequestBody tokenDto: TokenDto, request: HttpServletRequest): TokenDto =
        userService.updateRefreshToken(tokenDto, request)
}