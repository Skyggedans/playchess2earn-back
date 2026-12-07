package com.playchess2earn.chess.seo

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal

class SeoServiceTest {
    private val userProvider = mock(SeoUserProvider::class.java)
    private val gameProvider = mock(SeoGameProvider::class.java)
    private val sponsorProvider = mock(SeoSponsorProvider::class.java)
    private val origin = "https://playinchess.com"
    private val service = SeoService(userProvider, gameProvider, sponsorProvider, origin)

    // ---- the public lists ------------------------------------------------

    @Test
    fun `the watch and tournament lists are indexable, with the head the app already serves`() {
        // Both are public to a signed-out visitor and both fell through to
        // the catch-all, which answers with the site name, a generic blurb
        // and `noindex` — the two pages a search for "watch chess for money"
        // should land on, hidden (EG-325).
        val watch = service.renderHead("/watch")
        val tournaments = service.renderHead("/tournaments")

        assertThat(watch).contains("<title>Watch live chess games")
        assertThat(watch).contains("https://playinchess.com/watch")
        assertThat(watch).doesNotContain("noindex")
        assertThat(service.renderBody("/watch")).contains("Watch live chess")

        assertThat(tournaments).contains("<title>Chess tournaments for money")
        assertThat(tournaments).contains("https://playinchess.com/tournaments")
        assertThat(tournaments).doesNotContain("noindex")
        assertThat(service.renderBody("/tournaments")).contains("Chess tournaments")
    }

    @Test
    fun `the puzzles showcase is indexable and has crawlable content`() {
        // EG-881: a signed-out visitor now reads a showcase at /puzzles in the
        // normal shell instead of being bounced to /signin, so the page is
        // worth indexing. Its head agrees with the app's own resolver.
        val head = service.renderHead("/puzzles")

        assertThat(head).contains("<title>Chess puzzles")
        assertThat(head).doesNotContain("noindex")
        assertThat(head).contains("free daily puzzle")

        val body = service.renderBody("/puzzles")

        assertThat(body).contains("<h1>")
        listOf("daily puzzle", "duel", "race", "rush", "tournament").forEach { mode ->
            assertThat(body.lowercase()).describedAs(mode).contains(mode)
        }
    }

    @Test
    fun `neither list is mistaken for a game id`() {
        assertThat(service.renderHead("/watch")).doesNotContain("Live chess game")
        assertThat(service.renderHead("/tournaments")).doesNotContain("Live chess game")
        assertThat(service.renderHead("/puzzles")).doesNotContain("Live chess game")
    }

    // ---- sponsors --------------------------------------------------------

    @Test
    fun `a brand page gets its own head and a crawlable body`() {
        given(sponsorProvider.sponsorBySlug("nordwing")).willReturn(sponsor())

        val head = service.renderHead("/sponsor/nordwing")
        val body = service.renderBody("/sponsor/nordwing")

        // The em dash is entity-escaped in the head, unlike in the body.
        assertThat(head).contains("<title>NORDWING &mdash; Chess sponsor")
        assertThat(head).contains("\"@type\":\"Organization\"")
        assertThat(head).contains("\"sameAs\":[\"https://nordwing.example.com\"]")
        assertThat(head).doesNotContain("noindex")
        assertThat(body).contains("NORDWING — Chess sponsor")
        assertThat(body).contains("Nordwing Spring Marathon")
    }

    @Test
    fun `the sponsors page is not mistaken for a game id`() {
        // Without `sponsors` in the reserved set this resolved as
        // SeoRoute.Game("sponsors") and served a "Live chess game" head.
        val head = service.renderHead("/sponsors")

        assertThat(head).contains("Sponsor a tournament")
        assertThat(head).doesNotContain("chess game")
    }

    @Test
    fun `a brand's private area is never served a brand page`() {
        val head = service.renderHead("/brand")

        assertThat(head).doesNotContain("Chess sponsor")
    }

    @Test
    fun `an unknown brand is noindex rather than a 404`() {
        given(sponsorProvider.sponsorBySlug("ghost")).willReturn(null)

        assertThat(service.renderHead("/sponsor/ghost")).contains("noindex")
        assertThat(service.renderBody("/sponsor/ghost")).isEmpty()
    }

    @Test
    fun `a brand with no description of its own still gets a real one`() {
        given(sponsorProvider.sponsorBySlug("nordwing")).willReturn(sponsor(about = null))

        assertThat(service.renderHead("/sponsor/nordwing")).contains("2 tournaments so far")
    }

    @Test
    fun `a brand with a single event does not get an s on the end of it`() {
        given(sponsorProvider.sponsorBySlug("nordwing")).willReturn(sponsor(about = null, events = 1))

        assertThat(service.renderHead("/sponsor/nordwing")).contains("1 tournament so far")
        assertThat(service.renderBody("/sponsor/nordwing")).contains("1 tournament sponsored")
    }

    private fun sponsor(
        about: String? = "Backing competitive rapid chess across Europe.",
        events: Int = 2,
    ) = SeoSponsor(
        slug = "nordwing",
        name = "NORDWING",
        about = about,
        logoUrl = null,
        website = "https://nordwing.example.com",
        industry = "Aviation · travel",
        verified = true,
        tournamentsSponsored = events,
        playersReached = 8420,
        events = listOf(
            SeoSponsorEvent("Nordwing Spring Marathon", java.time.Instant.parse("2026-08-03T18:00:00Z")),
            SeoSponsorEvent("Nordwing Weekly Arena #12", java.time.Instant.parse("2026-08-10T18:00:00Z")),
        ),
    )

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
        waiting: Boolean = false,
        stake: BigDecimal = BigDecimal.TEN,
    ) = SeoGameSummary(id, white, black, result, variant, speed, sans, finished, rated, waiting, stake, null)

    private fun openTable(
        white: String? = "white",
        black: String? = null,
        stake: BigDecimal = BigDecimal.TEN,
    ) = game(
        white = white,
        black = black,
        result = "*",
        sans = null,
        finished = false,
        rated = false,
        waiting = true,
        stake = stake,
    )

    @Test
    fun `profile head carries title, canonical, og and profile json-ld`() {
        given(userProvider.profileByNickname("magnus"))
            .willReturn(profile(bio = "Best player", country = "NO", gamesCompleted = 42))

        val head = service.renderHead("/@magnus")

        assertThat(head).contains("<title>magnus (2850)")
        assertThat(head).contains("property=\"og:title\"")
        assertThat(head).contains("<link rel=\"canonical\" href=\"https://playinchess.com/@magnus\">")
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
    fun `home organization names our social profiles and support email`() {
        val head = service.renderHead("/")

        // What ties the site to its profiles in a knowledge panel: the same
        // three channels the footers link (front EG-829).
        assertThat(head).contains(
            "\"sameAs\":[\"https://www.facebook.com/playinchess\"," +
                "\"https://x.com/playinchess_com\"," +
                "\"https://www.linkedin.com/company/playinchess/\"]",
        )
        assertThat(head).contains("\"email\":\"info@playinchess.com\"")
    }

    @Test
    fun `a shared link previews the PlayInChess card, sized, described and in the site's voice`() {
        // EG-847: the old og-default.png still said PlayChess2Earn, and the
        // description sold play-to-earn. A new URL so platform caches miss.
        listOf("/", "/watch", "/terms", "/no-such-page").forEach { path ->
            val head = service.renderHead(path)

            assertThat(head).describedAs(path).contains("""<meta property="og:image" content="$origin/og-image-v2.png">""")
            assertThat(head).describedAs(path).contains("""<meta property="og:image:width" content="1200">""")
            assertThat(head).describedAs(path).contains("""<meta property="og:image:height" content="630">""")
            assertThat(head).describedAs(path).contains("og:image:alt")
            assertThat(head).describedAs(path).contains("""<meta property="og:locale" content="en_US">""")
            assertThat(head).describedAs(path).doesNotContain("og-default.png")
            assertThat(head).describedAs(path).doesNotContainIgnoringCase("play-to-earn")
        }

        assertThat(service.renderHead("/")).contains("for money or for free")
        assertThat(service.renderBody("/")).doesNotContainIgnoringCase("play-to-earn")
    }

    @Test
    fun `every head names our X account as the card's site`() {
        // How X attributes a shared link's card to @playinchess_com.
        listOf("/", "/watch", "/terms").forEach { path ->
            assertThat(service.renderHead(path))
                .describedAs(path)
                .contains("""<meta name="twitter:site" content="@playinchess_com">""")
        }
    }

    @Test
    fun `players head is indexable`() {
        val head = service.renderHead("/players")

        assertThat(head).contains("Leaderboard")
        assertThat(head).doesNotContain("noindex")
    }

    @Test
    fun `the promo landing is indexable and carries its own title`() {
        val head = service.renderHead("/welcome")

        // It used to fall through to the generic catch-all, which is noindex —
        // so the one page built to be found was the one page hidden.
        assertThat(head).doesNotContain("noindex")
        assertThat(head).contains("Chess played for real stakes")
        assertThat(head).contains("""<link rel="canonical" href="$origin/welcome">""")
        assertThat(head).contains("""<meta property="og:url" content="$origin/welcome">""")
    }

    @Test
    fun `the promo landing has a crawlable body`() {
        val body = service.renderBody("/welcome")

        assertThat(body).contains("<h1>Chess played for real stakes</h1>")
        assertThat(body).contains("escrow")
        assertThat(body).contains("""<a href="/players">""")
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

    // ---- open tables -----------------------------------------------------

    @Test
    fun `an open table is described, not reported missing`() {
        // The waiting room hands this link out by design, so every paste of it
        // into a chat used to preview as "this game does not exist".
        given(gameProvider.summaryById("g1")).willReturn(openTable())

        val head = service.renderHead("/g1")

        assertThat(head).contains("white is waiting for an opponent")
        assertThat(head).contains("10 USDT")
        assertThat(head).doesNotContain("Game not found")
    }

    @Test
    fun `an open table stays out of the index`() {
        given(gameProvider.summaryById("g1")).willReturn(openTable())

        assertThat(service.renderHead("/g1")).contains("noindex")
    }

    @Test
    fun `an open table taken from the black seat still names its host`() {
        given(gameProvider.summaryById("g1")).willReturn(openTable(white = null, black = "black"))

        assertThat(service.renderHead("/g1")).contains("black is waiting for an opponent")
    }

    @Test
    fun `a free open table says so rather than inventing a stake`() {
        given(gameProvider.summaryById("g1")).willReturn(openTable(stake = BigDecimal.ZERO))

        assertThat(service.renderHead("/g1")).contains("no stake")
    }

    @Test
    fun `an open table's body invites rather than reporting a result`() {
        given(gameProvider.summaryById("g1")).willReturn(openTable())

        val body = service.renderBody("/g1")

        assertThat(body).contains("white is waiting for an opponent")
        assertThat(body).doesNotContain("Result:")
        assertThat(body).contains("/@white")
    }

    @Test
    fun `the public content pages carry indexable heads of their own`() {
        // Each fell to the `/:id` catch-all and was served "Game not found"
        // plus noindex (EG-831). The titles are the front resolver's.
        mapOf(
            "/promotions" to "Promotions",
            "/variants" to "Chess variants guide",
            "/careers" to "Careers",
            "/contact" to "Contact us",
            "/blog" to "Blog",
            "/terms" to "Terms of service",
            "/privacy" to "Privacy policy",
            "/fair-play" to "Fair play",
            "/eligible-jurisdictions" to "Where you can play",
        ).forEach { (path, title) ->
            val head = service.renderHead(path)

            assertThat(head).describedAs(path).contains("<title>$title &mdash; PlayInChess</title>")
            assertThat(head).describedAs(path).contains("""<link rel="canonical" href="$origin$path">""")
            assertThat(head).describedAs(path).doesNotContain("noindex")
            assertThat(head).describedAs(path).doesNotContain("play-to-earn chess with live video")
        }
    }

    @Test
    fun `the fair-play explainer carries its video as a VideoObject and the body links the watch page`() {
        // EG-887: the explainer video sits at the top of /fair-play. The same
        // values as the front's poster, so a search result can show it.
        val head = service.renderHead("/fair-play")
        val jsonLd =
            head
                .substringAfter("""<script type="application/ld+json">""", "")
                .substringBefore("</script>")
        val video = ObjectMapper().readTree(jsonLd)

        assertThat(video.path("@context").asText()).isEqualTo("https://schema.org")
        assertThat(video.path("@type").asText()).isEqualTo("VideoObject")
        assertThat(video.path("name").asText()).isEqualTo("How PlayInChess Works: Fair Play, Anti-Cheat & Payments")
        assertThat(video.path("description").asText()).isEqualTo(
            "Chess for real stakes, where only the board decides. This video explains, honestly, " +
                "how your money is held, how we fight cheating, where that protection ends",
        )
        assertThat(video.path("thumbnailUrl").asText()).isEqualTo("https://i.ytimg.com/vi/pwswQLXS2a8/maxresdefault.jpg")
        assertThat(video.path("uploadDate").asText()).isEqualTo("2026-11-24T16:57:06-08:00")
        assertThat(video.path("duration").asText()).isEqualTo("PT3M59S")
        assertThat(video.path("embedUrl").asText()).isEqualTo("https://www.youtube-nocookie.com/embed/pwswQLXS2a8")
        assertThat(video.path("contentUrl").asText()).isEqualTo("https://www.youtube.com/watch?v=pwswQLXS2a8")
        assertThat(head).doesNotContain("noindex")

        val body = service.renderBody("/fair-play")

        assertThat(body).contains("""<a href="https://www.youtube.com/watch?v=pwswQLXS2a8">""")
        assertThat(body).contains("How PlayInChess Works: Fair Play, Anti-Cheat &amp; Payments")
    }

    @Test
    fun `no other content page carries the fair-play video`() {
        listOf("/terms", "/privacy", "/variants").forEach { path ->
            assertThat(service.renderHead(path)).describedAs(path).doesNotContain("VideoObject")
            assertThat(service.renderBody(path)).describedAs(path).doesNotContain("pwswQLXS2a8")
        }
    }

    @Test
    fun `the invite and admin first segments are never game ids`() {
        listOf("/join", "/t", "/admin").forEach { path ->
            assertThat(service.renderHead(path)).describedAs(path).doesNotContain("Game not found")
        }
    }

    @Test
    fun `a blog post has an indexable article head of its own`() {
        val path = "/blog/how-playinchess-was-built"
        val head = service.renderHead(path)

        assertThat(head).contains("<title>How PlayInChess was built &mdash; Blog &mdash; PlayInChess</title>")
        assertThat(head).contains("""<link rel="canonical" href="$origin$path">""")
        assertThat(head).contains("""<meta property="og:type" content="article">""")
        assertThat(head).contains("\"@type\":\"Article\"")
        assertThat(head).contains("\"datePublished\":\"2026-11-19\"")
        assertThat(head).doesNotContain("noindex")
        assertThat(service.renderBody(path)).contains("How PlayInChess was built")
    }

    @Test
    fun `an unknown blog post is not indexed`() {
        val head = service.renderHead("/blog/no-such-post")

        assertThat(head).contains("Post not found")
        assertThat(head).contains("noindex")
    }

    @Test
    fun `a game id is still resolved as a game`() {
        given(gameProvider.summaryById("g1")).willReturn(game())

        assertThat(service.renderHead("/g1")).contains("white vs black")
    }

    @Test
    fun `public single-segment routes are not mistaken for game ids`() {
        // `/:id` is a catch-all, so anything missing from RESERVED_TOP_LEVEL
        // served a "Game not found" head plus noindex -- the landing page among
        // them.
        listOf(
            "/welcome",
            "/watch",
            "/play",
            "/puzzles",
            "/tournaments",
            "/referrals",
            "/notifications",
            "/messages",
            "/onboarding",
            "/appeal",
            "/eligible-jurisdictions",
        ).forEach { path ->
            val head = service.renderHead(path)

            assertThat(head).describedAs(path).doesNotContain("Game not found")
            // The game head's own wording, rather than the substring "chess
            // game": /watch's title legitimately reads "Watch live chess
            // games" (EG-325).
            assertThat(head).describedAs(path).doesNotContain("Live chess game ")
            assertThat(head).describedAs(path).doesNotContain("chess game —")
        }
    }
}
