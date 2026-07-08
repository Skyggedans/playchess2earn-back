package com.playchess2earn.chess.shared.privacy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test


/**
 * The shared gating rule reused for challenge and online-status visibility:
 * EVERYONE is public, FRIENDS is self + friends, NOBODY is self only.
 */
class AudiencePolicyTest {

    @Test
    fun everyoneAllowsEveryViewer() {
        for (isSelf in listOf(true, false)) {
            for (isFriend in listOf(true, false)) {
                assertThat(AudiencePolicy.EVERYONE.allows(isSelf, isFriend))
                    .`as`("EVERYONE(self=$isSelf, friend=$isFriend)")
                    .isTrue()
            }
        }
    }

    @Test
    fun friendsAllowsSelfAndFriendsOnly() {
        assertThat(AudiencePolicy.FRIENDS.allows(isSelf = true, isFriend = false)).isTrue()
        assertThat(AudiencePolicy.FRIENDS.allows(isSelf = false, isFriend = true)).isTrue()
        assertThat(AudiencePolicy.FRIENDS.allows(isSelf = false, isFriend = false)).isFalse()
    }

    @Test
    fun nobodyAllowsSelfOnly() {
        assertThat(AudiencePolicy.NOBODY.allows(isSelf = true, isFriend = false)).isTrue()
        assertThat(AudiencePolicy.NOBODY.allows(isSelf = false, isFriend = true)).isFalse()
        assertThat(AudiencePolicy.NOBODY.allows(isSelf = false, isFriend = false)).isFalse()
    }
}
