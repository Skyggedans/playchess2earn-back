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

    /**
     * Always true, deliberately. A Tribunal lock must NOT block authentication:
     * a locked player has to sign in to read the lockout screen, appeal, and see
     * where their money stands. Locks are enforced per-action instead, as 423 --
     * see `LobbyService.requireUnlocked`.
     */
    override fun isAccountNonLocked(): Boolean = true

    override fun isCredentialsNonExpired(): Boolean = true

    /**
     * Whether the account is open. False for a closed (soft-deleted) one, which
     * makes Spring throw `DisabledException` -- answered as 403 ACCOUNT_DISABLED.
     *
     * This used to be hardcoded true, so a deleted account kept working. It does
     * NOT cover e-mail verification: that is a separate state ([User.emailConfirmedAt])
     * checked in `AuthController.login`, because an unconfirmed user needs a
     * different answer and a way to resend the link.
     */
    override fun isEnabled(): Boolean = user.enabled
}
