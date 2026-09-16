package com.playchess2earn.chess.shared.security.oauth2


abstract class OAuth2UserInfo(val attributes: Map<String, Any>) {
    abstract val id: String?
    abstract val name: String?
    abstract val firstName: String?
    abstract val lastName: String?
    abstract val email: String

    /**
     * Whether the provider itself has proven [email]. Everything that follows
     * from the address -- opening an account on it, and above all linking to
     * an account that already has it -- rests on this being true.
     */
    abstract val emailVerified: Boolean
}
