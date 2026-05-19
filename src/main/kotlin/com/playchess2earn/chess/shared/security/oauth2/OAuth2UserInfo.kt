package com.playchess2earn.chess.shared.security.oauth2


abstract class OAuth2UserInfo(val attributes: Map<String, Any>) {
    abstract val id: String?
    abstract val name: String?
    abstract val firstName: String?
    abstract val lastName: String?
    abstract val email: String
}