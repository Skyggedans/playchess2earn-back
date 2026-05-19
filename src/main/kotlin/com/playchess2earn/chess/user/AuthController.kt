package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.user.dto.LoginDto
import com.playchess2earn.chess.user.dto.TokenDto
import com.playchess2earn.chess.user.dto.UserCreateDto
import jakarta.validation.Valid
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.web.bind.annotation.*


@RestController
@RequestMapping("/auth")
class AuthController(
    private val authenticationManager: AuthenticationManager,
    private val userService: UserService,
    private val jwtProvider: JwtProvider
) {
    @PostMapping("/login")
    fun login(@RequestBody login: LoginDto): TokenDto {
        val authentication =
            authenticationManager.authenticate(UsernamePasswordAuthenticationToken(login.username, login.password))
        val accessToken = jwtProvider.createAccessToken(authentication)
        val refreshToken = jwtProvider.createRefreshToken()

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
    fun refreshToken(@RequestBody tokenDto: TokenDto): TokenDto = userService.updateRefreshToken(tokenDto)
}