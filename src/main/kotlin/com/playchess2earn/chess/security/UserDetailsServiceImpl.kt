package com.playchess2earn.chess.security

import com.playchess2earn.chess.service.UserService
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.stereotype.Service

@Service
class UserDetailsServiceImpl(
    private val userService: UserService,
) : UserDetailsService {
    override fun loadUserByUsername(email: String): UserDetails {
        val user = userService.loadUserByEmail(email)

        return UserPrincipal(user)
    }
}