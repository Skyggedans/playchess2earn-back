package com.playchess2earn.chess.shared.security.oauth2

import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error

/**
 * What Google's userinfo says about a person.
 *
 * Only `sub` and `email` come with every grant. The profile claims (`name`,
 * `given_name`, `family_name`, `picture`) come with the `profile` scope, which
 * a player may decline, and any of them may be missing even then -- so they are
 * read as optional, never cast. A declined scope used to be a
 * NullPointerException inside the security filter chain: a Whitelabel 500 on the
 * API host and a sign-in popup that never returned to the app (EG-428).
 */
class GoogleOAuth2UserInfo(
    attributes: Map<String, Any>,
) : OAuth2UserInfo(attributes) {
    override val id: String?
        get() = attributes["sub"] as? String

    override val name: String?
        get() = attributes["name"] as? String

    override val firstName: String?
        get() = attributes["given_name"] as? String

    override val lastName: String?
        get() = attributes["family_name"] as? String

    /**
     * The address Google vouches for. Without one there is no account to open
     * or link, so its absence is a refusal the app can show -- an
     * [OAuth2AuthenticationException] reaches the failure handler from inside
     * the filter chain, where anything else is a 500.
     */
    override val email: String
        get() =
            attributes["email"] as? String
                ?: throw OAuth2AuthenticationException(
                    OAuth2Error(OAuth2RefusalCodes.OAUTH_FAILED, "Google did not share an e-mail address", null),
                )

    // A JSON boolean in Google's userinfo. Absent, or anything but true, is
    // "not verified": the safe reading of a claim we cannot see.
    override val emailVerified: Boolean
        get() = attributes["email_verified"] == true
}
