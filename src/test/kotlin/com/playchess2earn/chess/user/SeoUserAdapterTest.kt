package com.playchess2earn.chess.user

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock


class SeoUserAdapterTest {
    private val userRepository = mock(UserRepository::class.java)
    private val statsProvider = mock(UserGameStatsProvider::class.java)
    private val adapter = SeoUserAdapter(userRepository, statsProvider)

    @Test
    fun `maps a user to a seo profile with games completed`() {
        val user = User(
            id = 7,
            email = "m@x",
            nickname = "magnus",
            roles = listOf(UserRole.USER),
            country = "NO",
            bio = "hi",
            rating = 2850,
        )

        given(userRepository.findByNickname("magnus")).willReturn(user)
        given(statsProvider.statsFor(7))
            .willReturn(UserGameStats(timePlayedMs = 0, gamesCompleted = 42, gamesStarted = 50))

        val profile = adapter.profileByNickname("magnus")!!

        assertThat(profile.nickname).isEqualTo("magnus")
        assertThat(profile.rating).isEqualTo(2850)
        assertThat(profile.gamesCompleted).isEqualTo(42)
        assertThat(profile.country).isEqualTo("NO")
        assertThat(profile.bio).isEqualTo("hi")
    }

    @Test
    fun `returns null for an unknown nickname`() {
        given(userRepository.findByNickname("ghost")).willReturn(null)

        assertThat(adapter.profileByNickname("ghost")).isNull()
    }
}
