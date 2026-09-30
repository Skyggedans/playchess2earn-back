package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.user.OAuth2User
import org.springframework.stereotype.Service


/**
 * Turns what Google says about a person into our [UserPrincipal], opening or
 * linking the account on the way.
 *
 * Runs inside the security filter chain (`OAuth2LoginAuthenticationProvider`).
 * Only an `AuthenticationException` reaches the failure handler from there,
 * and only an `OAuth2AuthenticationException` carries a code the app can act
 * on; anything else propagates to Tomcat as a Whitelabel 500 and the OAuth
 * popup never returns to the app. So every refusal here is one of those,
 * carrying a code from [OAuth2RefusalCodes] -- never an `ApiException`.
 *
 * An address that is already registered is linked, whatever opened the
 * account: a password account gets Google as a second way in, and keeps its
 * password if -- and only if -- its own confirmation link had already proven
 * the inbox (see `UserService.updateOauth2User` for why an unproven one has to
 * go). That is safe only because an unverified address is refused first, for
 * new and existing accounts alike.
 */
@Service
class CustomOAuth2UserService(
    private val userService: UserService,
    private val userRepository: UserRepository,
    private val delegate: OAuth2UserService<OAuth2UserRequest, OAuth2User>,
) : OAuth2UserService<OAuth2UserRequest, OAuth2User> {
    /**
     * The constructor Spring uses. [delegate] is the call to Google's userinfo
     * endpoint, taken as a parameter so tests can stand it in -- but it is NOT
     * left for the container to resolve: this bean is itself an
     * `OAuth2UserService<OAuth2UserRequest, OAuth2User>`, and Spring's last
     * resort for an unmatched dependency is the bean itself, which through a
     * constructor is a cycle that fails at startup and that no test here runs.
     */
    @Autowired
    constructor(
        userService: UserService,
        userRepository: UserRepository,
    ) : this(userService, userRepository, DefaultOAuth2UserService())

    private val log = LoggerFactory.getLogger(javaClass)

    override fun loadUser(userRequest: OAuth2UserRequest): OAuth2User {
        val provider = userRequest.clientRegistration.registrationId
        val oAuth2User = delegate.loadUser(userRequest)
        val oAuth2UserInfo = OAuth2UserFactory.getOAuth2UserInfo(provider, oAuth2User.attributes)

        // Before the lookup, so an unverified address learns nothing and
        // touches nothing.
        if (!oAuth2UserInfo.emailVerified) {
            throw refusal(OAuth2RefusalCodes.EMAIL_NOT_VERIFIED, "Google has not verified this e-mail address")
        }

        // Case-insensitive: Google reports the address lower-cased, and a
        // password account may have stored it as typed (EG-427).
        val user = when (val existing = userRepository.findByEmailIgnoringCase(oAuth2UserInfo.email)) {
            null -> openAccount(oAuth2UserInfo)
            else -> {
                // The password path gets this from `UserPrincipal.isEnabled`;
                // nothing on this path consults it, so it is checked here. A
                // closed account must not come back to life through Google.
                //
                // Reads `enabled` as "closed" only because V118 has run: before
                // it, every Google account opened before aa4df31 sat at false
                // without ever having been closed, and this gate would have
                // locked each of them out for good.
                if (!existing.enabled) {
                    throw refusal(OAuth2RefusalCodes.ACCOUNT_DISABLED, "This account was closed")
                }

                userService.updateOauth2User(existing, oAuth2UserInfo)
            }
        }

        return UserPrincipal(user, oAuth2User.attributes)
    }

    /**
     * The new-account branch, the one place here a save can still fail after
     * every check has passed: two sign-ups racing for one derived nickname, or
     * for one address, both clear `UserService.availableNickname` and meet the
     * unique index when the transaction commits -- which is on the way out of
     * `createOauth2User`, so it surfaces right here. Thrown as it is, that is a
     * Whitelabel 500 on the API host and a popup that never returns (EG-428);
     * as OAUTH_FAILED the app says so, and the next attempt links or opens the
     * account as usual.
     */
    private fun openAccount(info: OAuth2UserInfo): User =
        try {
            userService.createOauth2User(info)
        } catch (e: AuthenticationException) {
            throw e
        } catch (e: RuntimeException) {
            log.warn("A Google sign-up could not open its account", e)

            throw refusal(OAuth2RefusalCodes.OAUTH_FAILED, "The account could not be opened")
        }

    private fun refusal(code: String, message: String) =
        OAuth2AuthenticationException(OAuth2Error(code, message, null))
}
