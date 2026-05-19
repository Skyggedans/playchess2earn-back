package com.playchess2earn.chess.shared.security

import com.playchess2earn.chess.user.User
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.oauth2.core.user.OAuth2User


class UserPrincipal(
    val user: User,
    val attrs: Map<String, Any> = emptyMap()
)  : UserDetails, OAuth2User {
    val id = user.id

    override fun getAttributes(): Map<String, Any> = attrs

    override fun getName(): String = user.email

    override fun getAuthorities(): Collection<GrantedAuthority?> = user.roles.map { role ->
        SimpleGrantedAuthority(role.name)
    }

    override fun getPassword(): String? = user.password

    override fun getUsername(): String = user.email

    override fun isAccountNonExpired(): Boolean = true

    override fun isAccountNonLocked(): Boolean = true

    override fun isCredentialsNonExpired(): Boolean = true

    override fun isEnabled(): Boolean = true
}
