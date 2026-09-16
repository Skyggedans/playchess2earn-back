package com.playchess2earn.chess.shared.security.oauth2


class GoogleOAuth2UserInfo(attributes: Map<String, Any>) : OAuth2UserInfo(attributes) {
    override val id: String
        get() = attributes["sub"] as String

    override val name: String
        get() = attributes["name"] as String

    override val firstName: String
        get() = attributes["given_name"] as String

    override val lastName: String
        get() = attributes["family_name"] as String

    override val email: String
        get() = attributes["email"] as String

    // A JSON boolean in Google's userinfo. Absent, or anything but true, is
    // "not verified": the safe reading of a claim we cannot see.
    override val emailVerified: Boolean
        get() = attributes["email_verified"] == true
}
