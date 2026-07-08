package com.playchess2earn.chess.user

import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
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
        val userId = userService.getAuthenticatedUser(authentication).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
        val sessionId = sessionService.create(userId, request)
        val accessToken = jwtProvider.createAccessToken(authentication, sessionId)
        val refreshToken = jwtProvider.createRefreshToken(sessionId)

        return TokenDto(accessToken, refreshToken)
    }

    @PostMapping("/signup")
    fun signup(@RequestBody createDto: @Valid UserCreateDto) {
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