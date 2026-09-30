package com.playchess2earn.chess.shared.security.oauth2

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.core.OAuth2AuthenticationException

/**
 * Only `sub` and `email` come with every Google grant; the profile claims come
 * with the `profile` scope, which a player may decline. Every read of a claim
 * that can be missing used to be an unchecked cast -- a NullPointerException
 * inside the security filter chain, a Whitelabel 500 on the API host and a
 * sign-in popup that never returned to the app (EG-428).
 */
class GoogleOAuth2UserInfoTest {
    @Test
    fun `a declined profile scope leaves the profile claims empty instead of throwing`() {
        val info = GoogleOAuth2UserInfo(mapOf("sub" to "1", "email" to "alex@x.com", "email_verified" to true))

        assertThat(info.name).isNull()
        assertThat(info.firstName).isNull()
        assertThat(info.lastName).isNull()
        assertThat(info.email).isEqualTo("alex@x.com")
    }

    @Test
    fun `no address is a refusal the app can show`() {
        val info = GoogleOAuth2UserInfo(mapOf("sub" to "1", "email_verified" to true))

        val ex = assertThrows(OAuth2AuthenticationException::class.java) { info.email }

        assertThat(ex.error.errorCode).isEqualTo(OAuth2RefusalCodes.OAUTH_FAILED)
    }

    @Test
    fun `a provider this build does not know is a refusal, not a 500`() {
        // Unreachable with Google as the only registration; the day a second
        // one is added it must fail into the app, not into Tomcat.
        val ex =
            assertThrows(OAuth2AuthenticationException::class.java) {
                OAuth2UserFactory.getOAuth2UserInfo("github", mapOf("id" to 1))
            }

        assertThat(ex.error.errorCode).isEqualTo(OAuth2RefusalCodes.OAUTH_FAILED)
    }
}
