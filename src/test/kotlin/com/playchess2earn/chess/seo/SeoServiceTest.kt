package com.playchess2earn.chess.seo

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

class SeoServiceTest {
    private val userProvider = mock(SeoUserProvider::class.java)
    private val gameProvider = mock(SeoGameProvider::class.java)
    private val service = SeoService(userProvider, gameProvider, "https://playchess2earn.com")

    private fun profile(
        nickname: String = "magnus",
        rating: Int = 2850,
        bio: String? = null,
        country: String? = null,
        avatarUrl: String? = null,
        gamesCompleted: Int = 0,
    ) = SeoProfile(nickname, rating, bio, country, avatarUrl, gamesCompleted, null)

    private fun game(
        id: String = "g1",
        white: String? = "white",
        black: String? = "black",
        result: String = "1-0",
        variant: GameVariant = GameVariant.CLASSIC,
        speed: Speed = Speed.BLITZ,
        sans: String? = "e4 e5",
        finished: Boolean = true,
        rated: Boolean = true,
    ) = SeoGameSummary(id, white, black, result, variant, speed, sans, finished, rated, null)

    @Test
    fun `profile head carries title, canonical, og and profile json-ld`() {
        given(userProvider.profileByNickname("magnus"))
            .willReturn(profile(bio = "Best player", country = "NO", gamesCompleted = 42))

        val head = service.renderHead("/@magnus")

        assertThat(head).contains("<title>magnus (2850)")
        assertThat(head).contains("property=\"og:title\"")
        assertThat(head).contains("<link rel=\"canonical\" href=\"https://playchess2earn.com/@magnus\">")
        assertThat(head).contains("\"@type\":\"ProfilePage\"")
        assertThat(head).doesNotContain("noindex")
    }

    @Test
    fun `unknown profile is noindex`() {
        given(userProvider.profileByNickname("ghost")).willReturn(null)

        assertThat(service.renderHead("/@ghost")).contains("noindex")
    }

    @Test
    fun `profile head escapes html in the nickname`() {
        given(userProvider.profileByNickname("a<b")).willReturn(profile(nickname = "a<b", rating = 1500))

        val head = service.renderHead("/@a<b")

        assertThat(head).doesNotContain("a<b")
        assertThat(head).contains("a&lt;b")
    }

    @Test
    fun `own profile is not treated as a public profile`() {
        assertThat(service.renderHead("/@me")).contains("noindex")
    }

    @Test
    fun `finished rated game head is indexable`() {
        given(gameProvider.summaryById("g1")).willReturn(game())

        val head = service.renderHead("/g1")

        assertThat(head).contains("white vs black")
        assertThat(head).doesNotContain("noindex")
    }

    @Test
    fun `casual or unfinished game head is noindex`() {
        given(gameProvider.summaryById("g2")).willReturn(game(id = "g2", rated = false))

        assertThat(service.renderHead("/g2")).contains("noindex")
    }

    @Test
    fun `home head has website and organization json-ld and is indexable`() {
        val head = service.renderHead("/")

        assertThat(head).contains("\"@type\":\"WebSite\"")
        assertThat(head).contains("\"@type\":\"Organization\"")
        assertThat(head).doesNotContain("noindex")
    }

    @Test
    fun `players head is indexable`() {
        val head = service.renderHead("/players")

        assertThat(head).contains("Leaderboard")
        assertThat(head).doesNotContain("noindex")
    }

    @Test
    fun `private route head is noindex`() {
        assertThat(service.renderHead("/settings")).contains("noindex")
    }

    @Test
    fun `head ignores the query string`() {
        given(gameProvider.summaryById("g1")).willReturn(game())

        assertThat(service.renderHead("/g1?utm=x")).contains("white vs black")
    }

    @Test
    fun `profile body has an h1 and an internal link`() {
        given(userProvider.profileByNickname("magnus")).willReturn(profile(gamesCompleted = 10))

        val body = service.renderBody("/@magnus")

        assertThat(body).contains("<h1>magnus")
        assertThat(body).contains("href=\"/players\"")
        assertThat(body).contains("id=\"seo-content\"")
    }

    @Test
    fun `game body links both players and lists moves`() {
        given(gameProvider.summaryById("g1")).willReturn(game())

        val body = service.renderBody("/g1")

        assertThat(body).contains("href=\"/@white\"")
        assertThat(body).contains("href=\"/@black\"")
        assertThat(body).contains("e4 e5")
    }

    @Test
    fun `game in progress does not publish its moves`() {
        given(gameProvider.summaryById("g3"))
            .willReturn(game(id = "g3", result = "*", sans = "e4 e5 Nf3", finished = false))

        val body = service.renderBody("/g3")

        // The fragment ships inside the initial HTML of a live game page; the move
        // list there is a free position feed for an engine overlay.
        assertThat(body).contains("<h1>white vs black")
        assertThat(body).doesNotContain("Moves:")
        assertThat(body).doesNotContain("Nf3")
    }

    @Test
    fun `private route body is empty`() {
        assertThat(service.renderBody("/settings")).isEmpty()
    }

    @Test
    fun `encoded nickname is decoded before the profile lookup`() {
        given(userProvider.profileByNickname("Garry Kasparov"))
            .willReturn(profile(nickname = "Garry Kasparov"))

        val head = service.renderHead("/@Garry%20Kasparov")

        assertThat(head).contains("<title>Garry Kasparov")
        assertThat(head).doesNotContain("noindex")
    }

    @Test
    fun `game body url-encodes player profile links`() {
        given(gameProvider.summaryById("g1")).willReturn(game(white = "Garry Kasparov"))

        val body = service.renderBody("/g1")

        assertThat(body).contains("href=\"/@Garry%20Kasparov\"")
        assertThat(body).contains(">Garry Kasparov</a>")
    }
}
