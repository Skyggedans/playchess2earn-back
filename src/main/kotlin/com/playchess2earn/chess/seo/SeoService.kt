package com.playchess2earn.chess.seo

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.util.HtmlUtils
import org.springframework.web.util.UriUtils
import java.math.BigDecimal
import java.nio.charset.StandardCharsets

/**
 * Renders the per-route SEO fragments that nginx injects into `index.html` via
 * SSI: a `<head>` block (title, description, canonical, Open Graph, Twitter card,
 * JSON-LD, robots) and a hidden `<body>` block with crawlable content. Both are
 * derived from the original request path (passed by nginx as `X-Original-URI`)
 * and read entity data through [SeoUserProvider] / [SeoGameProvider].
 *
 * Every interpolated value is HTML- or JSON-escaped. Fragments never set the
 * parent HTTP status, so unknown entities and non-indexable pages carry
 * `<meta name="robots" content="noindex">` rather than a 404.
 */
@Service
class SeoService(
    private val userProvider: SeoUserProvider,
    private val gameProvider: SeoGameProvider,
    private val sponsorProvider: SeoSponsorProvider,
    @Value("\${seo.public-origin:https://playinchess.com}")
    private val origin: String,
) {
    fun renderHead(originalUri: String): String =
        when (val route = routeOf(originalUri)) {
            is SeoRoute.Home -> buildHead(homeMeta())
            is SeoRoute.Welcome -> buildHead(welcomeMeta())
            is SeoRoute.Players -> buildHead(playersMeta())
            is SeoRoute.Watch -> buildHead(watchMeta())
            is SeoRoute.Tournaments -> buildHead(tournamentsMeta())
            is SeoRoute.Puzzles -> buildHead(puzzlesMeta())
            is SeoRoute.Profile -> profileHead(route.nickname, route.path)
            is SeoRoute.Game -> gameHead(route.id, route.path)
            is SeoRoute.Sponsors -> buildHead(sponsorsMeta())
            is SeoRoute.Sponsor -> sponsorHead(route.slug, route.path)
            is SeoRoute.Content -> buildHead(contentMeta(route.path, route.page))
            is SeoRoute.BlogPost -> blogPostHead(route.slug, route.path)
            is SeoRoute.Other -> buildHead(genericMeta(route.path))
        }

    fun renderBody(originalUri: String): String =
        when (val route = routeOf(originalUri)) {
            is SeoRoute.Home -> homeBody()
            is SeoRoute.Welcome -> welcomeBody()
            is SeoRoute.Players -> playersBody()
            is SeoRoute.Watch -> watchBody()
            is SeoRoute.Tournaments -> tournamentsBody()
            // Nothing a crawler may read: the hub itself is behind sign-in.
            is SeoRoute.Puzzles -> puzzlesBody()
            is SeoRoute.Profile -> profileBody(route.nickname)
            is SeoRoute.Game -> gameBody(route.id)
            is SeoRoute.Sponsors -> sponsorsBody()
            is SeoRoute.Sponsor -> sponsorBody(route.slug)
            is SeoRoute.Content -> contentBody(route.page)
            is SeoRoute.BlogPost -> blogPostBody(route.slug)
            is SeoRoute.Other -> ""
        }

    // --- routing ---

    private fun routeOf(originalUri: String): SeoRoute {
        val path = originalUri.substringBefore('?').ifEmpty { "/" }

        if (path == "/") return SeoRoute.Home

        // The public promo landing, and the one page a signed-out visitor is
        // redirected to from "/". Without this it falls through to the
        // catch-all below and is served `noindex` — the marketing page nobody
        // could find.
        if (path == "/welcome") return SeoRoute.Welcome

        if (path == "/players") return SeoRoute.Players

        // Public to a signed-out visitor, and the two pages a search for
        // watching or playing chess for money should land on. Without these
        // they fell to the catch-all and were served `noindex` (EG-325).
        if (path == "/watch") return SeoRoute.Watch

        if (path == "/tournaments") return SeoRoute.Tournaments

        // The puzzles showcase a signed-out visitor reads in the shell
        // (EG-881); a member's hub at the same address is client-side only.
        if (path == "/puzzles") return SeoRoute.Puzzles

        if (path == "/sponsors") return SeoRoute.Sponsors

        // The documents and policy pages (EG-831). Each fell to the `/:id`
        // catch-all below and was served "Game not found" plus `noindex`.
        CONTENT_PAGES[path.removePrefix("/")]?.let { return SeoRoute.Content(path, it) }

        val segments = path.split('/').filter { it.isNotEmpty() }

        if (segments.isEmpty()) return SeoRoute.Home

        val first = segments.first()

        if (first.startsWith("@")) {
            // X-Original-URI is URL-encoded; decode so nicknames with spaces or
            // unicode (e.g. "Garry%20Kasparov") match the stored value.
            val nickname = decode(first.substring(1))

            if (nickname.isNotEmpty() && nickname != "me") {
                return SeoRoute.Profile(nickname, path)
            }

            return SeoRoute.Other(path)
        }

        // Without this, `/sponsors` and `/sponsor/{slug}` fall through to the
        // catch-all below and a brand page is served the head of a live game.
        if (segments.size == 2 && first == "sponsor") {
            val slug = decode(segments[1])

            if (slug.isNotEmpty()) return SeoRoute.Sponsor(slug, path)
        }

        // A post the front bundles (EG-833); an unknown slug is answered too,
        // with noindex, rather than read as the site default.
        if (segments.size == 2 && first == "blog") return SeoRoute.BlogPost(decode(segments[1]), path)

        if (segments.size == 1 && first !in RESERVED_TOP_LEVEL) {
            return SeoRoute.Game(first, path)
        }

        return SeoRoute.Other(path)
    }

    // --- head meta ---

    private fun profileHead(
        nickname: String,
        path: String,
    ): String {
        val profile =
            userProvider.profileByNickname(nickname)
                ?: return buildHead(
                    HeadMeta(
                        title = "Player not found — $SITE_NAME",
                        description = "This player profile does not exist on $SITE_NAME.",
                        path = path,
                        index = false,
                    ),
                )

        return buildHead(
            HeadMeta(
                title = "${profile.nickname} (${profile.rating}) — Chess profile — $SITE_NAME",
                description = profileDescription(profile),
                path = path,
                ogType = "profile",
                ogImage = profile.avatarUrl,
                jsonLd = profileJsonLd(profile, "$origin$path"),
            ),
        )
    }

    private fun sponsorsMeta(): HeadMeta =
        HeadMeta(
            title = "Sponsor a tournament — $SITE_NAME",
            description =
                "Put your brand on a chess tournament: a branded header, a badge in the lobby " +
                    "and a page of your own. Prize contributions sit in escrow and unspent budget " +
                    "comes back.",
            path = "/sponsors",
        )

    private fun sponsorHead(
        slug: String,
        path: String,
    ): String {
        val sponsor =
            sponsorProvider.sponsorBySlug(slug)
                ?: return buildHead(
                    HeadMeta(
                        title = "Sponsor not found — $SITE_NAME",
                        description = "This sponsor does not exist on $SITE_NAME.",
                        path = path,
                        index = false,
                    ),
                )

        return buildHead(
            HeadMeta(
                title = "${sponsor.name} — Chess sponsor — $SITE_NAME",
                description = sponsorDescription(sponsor),
                path = path,
                ogType = "profile",
                ogImage = sponsor.logoUrl,
                jsonLd = sponsorJsonLd(sponsor, "$origin$path"),
            ),
        )
    }

    private fun sponsorDescription(sponsor: SeoSponsor): String {
        val about = sponsor.about?.takeIf { it.isNotBlank() }?.trim()

        if (about != null) return about

        return "${sponsor.name} sponsors chess on $SITE_NAME — " +
            "${plural(sponsor.tournamentsSponsored, "tournament")} so far, " +
            "reaching ${plural(sponsor.playersReached, "player")}."
    }

    /** "1 tournament", "12 tournaments". Every count here is user-visible copy. */
    private fun plural(count: Number, noun: String): String =
        if (count.toLong() == 1L) "1 $noun" else "$count ${noun}s"

    /**
     * `Organization`, not `Person` or `Event`. The page is about a company; the
     * events it funded are listed on it but each has its own page.
     */
    private fun sponsorJsonLd(
        sponsor: SeoSponsor,
        url: String,
    ): String =
        buildString {
            append("""{"@context":"https://schema.org","@type":"Organization"""")
            append(""","name":${jsonString(sponsor.name)}""")
            append(""","url":${jsonString(url)}""")

            sponsor.logoUrl?.let { append(""","logo":${jsonString(it)}""") }
            sponsor.website?.let { append(""","sameAs":[${jsonString(it)}]""") }
            sponsor.about?.takeIf { it.isNotBlank() }?.let { append(""","description":${jsonString(it.trim())}""") }

            append("""}""")
        }

    private fun sponsorsBody(): String =
        seoContent(
            "<h1>Sponsor a chess tournament</h1>" +
                "<p>Fund a prize pool and your brand carries the event: a branded header, a badge " +
                "in the lobby, and a sponsor page of your own. Contributions are held in escrow " +
                "and whatever the field does not win comes back.</p>" +
                """<p><a href="/tournaments">Browse tournaments on $SITE_NAME</a></p>""",
        )

    private fun sponsorBody(slug: String): String {
        val sponsor = sponsorProvider.sponsorBySlug(slug) ?: return ""

        val facts =
            buildList {
                add(esc(sponsor.industry))

                if (sponsor.tournamentsSponsored > 0) add("${plural(sponsor.tournamentsSponsored, "tournament")} sponsored")

                if (sponsor.playersReached > 0) add("${plural(sponsor.playersReached, "player")} reached")

                if (sponsor.verified) add("Verified by $SITE_NAME")
            }.joinToString(" · ")

        val about = sponsor.about?.takeIf { it.isNotBlank() }?.let { "<p>${esc(it.trim())}</p>" } ?: ""

        val events =
            sponsor.events
                .takeIf { it.isNotEmpty() }
                ?.joinToString("") { "<li>${esc(it.name)}</li>" }
                ?.let { "<ul>$it</ul>" }
                ?: ""

        return seoContent(
            "<h1>${esc(sponsor.name)} — Chess sponsor</h1>" +
                "<p>$facts.</p>" +
                about +
                events +
                """<p><a href="/sponsors">Sponsor a tournament on $SITE_NAME</a></p>""",
        )
    }

    private fun gameHead(
        id: String,
        path: String,
    ): String {
        val game =
            gameProvider.summaryById(id)
                ?: return buildHead(
                    HeadMeta(
                        title = "Game not found — $SITE_NAME",
                        description = "This chess game does not exist on $SITE_NAME.",
                        path = path,
                        index = false,
                    ),
                )

        val white = game.whiteNickname ?: "White"
        val black = game.blackNickname ?: "Black"
        val label = "${variantLabel(game.variant)} ${speedLabel(game.speed)}"

        // An open table is the link people actually share — the waiting room
        // hands it out by design — so it gets described rather than called
        // missing. Still `noindex`: nothing has happened at it yet.
        if (game.waiting) {
            val host = game.whiteNickname ?: game.blackNickname ?: "A player"

            return buildHead(
                HeadMeta(
                    title = "$host is waiting for an opponent — $label chess — $SITE_NAME",
                    description =
                        "Open table on $SITE_NAME: $label chess for ${stakeLabel(game.stake)}. " +
                            "Take the seat and play $host live, on camera.",
                    path = path,
                    ogType = "article",
                    index = false,
                ),
            )
        }

        return buildHead(
            HeadMeta(
                title = "$white vs $black — $label chess game — $SITE_NAME",
                description =
                    "$white vs $black · $label chess game on $SITE_NAME. " +
                        "Result ${game.resultText}. Replay the moves, video and evaluation.",
                path = path,
                ogType = "article",
                // Indexation policy: only finished, rated games.
                index = game.finished && game.rated,
            ),
        )
    }

    private fun homeMeta() =
        HeadMeta(
            title = "$SITE_NAME — Play Live Chess for Stakes",
            description =
                "Live video chess with real opponents — for money or for free. " +
                    "Fair-play checks, Glicko-2 ratings, tournaments and a global leaderboard.",
            path = "/",
            jsonLd = homeJsonLd(),
        )

    /**
     * Mirrors `resolveSeoMeta`'s `/welcome` branch in the Flutter repo
     * (`lib/src/core/seo/seo_meta_resolver.dart`) — the crawler and the
     * client-side navigation must not disagree about the same page.
     */
    private fun welcomeMeta() =
        HeadMeta(
            title = "$SITE_NAME — Chess played for real stakes",
            description =
                "Get matched by rating, play head-to-head for a stake you choose, and the " +
                    "winner takes the pot — settled in USDT or USDC. No house edge, " +
                    "fair-play monitored.",
            path = "/welcome",
        )

    private fun playersMeta() =
        HeadMeta(
            title = "Players & Leaderboard — $SITE_NAME",
            description =
                "Browse the $SITE_NAME leaderboard: top-rated players by variant and " +
                    "speed, live presence and follower counts.",
            path = "/players",
        )

    /** Mirrors `resolveSeoMeta`'s `/watch` branch in the Flutter repo. */
    private fun watchMeta() =
        HeadMeta(
            title = "Watch live chess games — $SITE_NAME",
            description =
                "Spectate live money games on $SITE_NAME board-first: real-stakes " +
                    "matches, ratings, clocks and prize pools, updated move by move.",
            path = "/watch",
        )

    /** Mirrors `resolveSeoMeta`'s `/tournaments` branch in the Flutter repo. */
    private fun tournamentsMeta() =
        HeadMeta(
            title = "Chess tournaments for money — $SITE_NAME",
            description =
                "Arena tournaments on $SITE_NAME: continuous pairing, live standings " +
                    "and real prize pools. Join a scheduled event or run your own with " +
                    "a guaranteed prize fund.",
            path = "/tournaments",
        )

    /**
     * The puzzles showcase a signed-out visitor reads in the normal shell
     * (EG-881). Indexable, and worded exactly as the app's own resolver words
     * it, so a crawler that runs JS and one that does not read the same head.
     */
    private fun puzzlesMeta() =
        HeadMeta(
            title = "Chess puzzles — $SITE_NAME",
            description =
                "Solve chess puzzles on $SITE_NAME: a free daily puzzle that keeps " +
                    "your streak and puzzle rating, plus duels, live races, rush and " +
                    "puzzle tournaments, with or without a stake.",
            path = "/puzzles",
        )

    private fun contentMeta(
        path: String,
        page: ContentPage,
    ) = HeadMeta(
        title = "${page.title} — $SITE_NAME",
        description = page.description,
        path = path,
        jsonLd = page.video?.let(::videoJsonLd),
    )

    /**
     * A page's video as a schema.org VideoObject, so a search result can show
     * it with its thumbnail and length.
     */
    private fun videoJsonLd(video: PageVideo): String =
        """{"@context":"https://schema.org","@type":"VideoObject",""" +
            """"name":${jsonString(video.name)},"description":${jsonString(video.description)},""" +
            """"thumbnailUrl":${jsonString(video.thumbnailUrl)},"uploadDate":${jsonString(video.uploadDate)},""" +
            """"duration":${jsonString(video.duration)},"embedUrl":${jsonString(video.embedUrl)},""" +
            """"contentUrl":${jsonString(video.watchUrl)}}"""

    private fun blogPostHead(
        slug: String,
        path: String,
    ): String {
        val post =
            BLOG_POSTS[slug]
                ?: return buildHead(
                    HeadMeta(
                        title = "Post not found — $SITE_NAME",
                        description = "This post does not exist on the $SITE_NAME blog.",
                        path = path,
                        index = false,
                    ),
                )

        return buildHead(
            HeadMeta(
                title = "${post.title} — Blog — $SITE_NAME",
                description = post.summary,
                path = path,
                ogType = "article",
                jsonLd = blogPostJsonLd(post, "$origin$path"),
            ),
        )
    }

    private fun blogPostJsonLd(
        post: BlogPostMeta,
        url: String,
    ): String =
        """{"@context":"https://schema.org","@type":"Article",""" +
            """"headline":${jsonString(post.title)},"description":${jsonString(post.summary)},""" +
            """"datePublished":${jsonString(post.publishedOn)},"url":${jsonString(url)},""" +
            """"mainEntityOfPage":${jsonString(url)},""" +
            """"image":${jsonString("$origin/$DEFAULT_OG_IMAGE")},""" +
            """"author":{"@type":"Organization","name":"$SITE_NAME","url":${jsonString("$origin/")}},""" +
            """"publisher":{"@type":"Organization","name":"$SITE_NAME",""" +
            """"logo":{"@type":"ImageObject","url":${jsonString("$origin/icons/Icon-512.png")}}}}"""

    private fun blogPostBody(slug: String): String {
        val post = BLOG_POSTS[slug] ?: return ""

        return seoContent(
            "<article><h1>${esc(post.title)}</h1><time datetime=\"${esc(post.publishedOn)}\">" +
                "${esc(post.publishedOn)}</time><p>${esc(post.summary)}</p></article>",
        )
    }

    private fun contentBody(page: ContentPage): String {
        val video =
            page.video
                ?.let { """<p>Watch: <a href="${esc(it.watchUrl)}">${esc(it.name)}</a></p>""" }
                ?: ""

        return seoContent("<h1>${esc(page.title)}</h1><p>${esc(page.description)}</p>$video")
    }

    private fun genericMeta(path: String) =
        HeadMeta(
            title = SITE_NAME,
            description =
                "$SITE_NAME — live video chess for money or for free, with Glicko-2 " +
                    "ratings and a global leaderboard.",
            path = path,
            index = false,
        )

    // --- body content (hidden, crawlable) ---

    private fun profileBody(nickname: String): String {
        val profile = userProvider.profileByNickname(nickname) ?: return ""

        val facts =
            buildList {
                add("Rating ${profile.rating}")

                if (profile.gamesCompleted > 0) add("${profile.gamesCompleted} games")

                if (!profile.country.isNullOrBlank()) add(esc(profile.country))
            }.joinToString(" · ")

        val bio = profile.bio?.takeIf { it.isNotBlank() }?.let { "<p>${esc(it.trim())}</p>" } ?: ""

        return seoContent(
            "<h1>${esc(profile.nickname)} — Chess profile</h1>" +
                "<p>$facts.</p>" +
                bio +
                """<p><a href="/players">Browse the $SITE_NAME leaderboard</a></p>""",
        )
    }

    private fun gameBody(id: String): String {
        val game = gameProvider.summaryById(id) ?: return ""

        val white = game.whiteNickname
        val black = game.blackNickname
        val label = "${variantLabel(game.variant)} ${speedLabel(game.speed)}"
        val heading = "${esc(white ?: "White")} vs ${esc(black ?: "Black")} — $label chess game"

        if (game.waiting) {
            val host = white ?: black

            return seoContent(
                "<h1>${esc(host ?: "A player")} is waiting for an opponent — $label chess</h1>" +
                    "<p>Open table on $SITE_NAME · ${esc(stakeLabel(game.stake))}.</p>" +
                    playerLink(host),
            )
        }

        // Moves only after the game is over. This fragment is served in the initial
        // HTML document for any /:id, so on a game in progress it would hand the
        // live position to anything that can read the page — an engine overlay does
        // not even have to touch the board canvas. Nothing is lost for search: the
        // head marks an unfinished game `noindex` anyway.
        val moves =
            game.sans
                ?.takeIf { game.finished && it.isNotBlank() }
                ?.let { "<p>Moves: ${esc(it)}</p>" }
                ?: ""

        return seoContent(
            "<h1>$heading</h1>" +
                "<p>Result: ${esc(game.resultText)}.</p>" +
                moves +
                playerLink(white) +
                playerLink(black),
        )
    }

    private fun homeBody() =
        seoContent(
            "<h1>$SITE_NAME — play live chess for stakes</h1>" +
                "<p>$SITE_NAME is live video chess with real opponents, for money or for free, " +
                "with fair-play checks, Glicko-2 ratings and a global leaderboard.</p>" +
                """<p><a href="/players">Players leaderboard</a></p>""",
        )

    private fun welcomeBody() =
        seoContent(
            "<h1>Chess played for real stakes</h1>" +
                "<p>Deposit in USDT or USDC, get matched at your rating, and play " +
                "head-to-head for a stake you choose. Both stakes lock in escrow and the " +
                "winner takes the pot, minus a flat platform fee — the platform never " +
                "plays against you.</p>" +
                "<h2>Fair play and anti-cheat</h2>" +
                "<p>Every staked game is screened for engine-level move matching and " +
                "unnatural move-time patterns. Flagged games are held before settlement " +
                "while the stake stays in escrow, a confirmed violation returns the wager " +
                "to the honest player, and every decision can be appealed.</p>" +
                "<h2>Ways to play</h2>" +
                "<p>Classic, Crazyhouse and Chess960 at bullet, blitz and rapid time " +
                "controls, plus tournaments, wager puzzles, over-the-board games and live " +
                "spectating.</p>" +
                """<p><a href="/players">Players leaderboard</a></p>""",
        )

    private fun playersBody() =
        seoContent(
            "<h1>Players &amp; leaderboard</h1>" +
                "<p>Top-rated $SITE_NAME players by variant and speed.</p>",
        )

    private fun watchBody() =
        seoContent(
            "<h1>Watch live chess games</h1>" +
                "<p>Live money games on $SITE_NAME, board first: the stake, both " +
                "ratings, the clocks and the prize pool, move by move.</p>",
        )

    private fun tournamentsBody() =
        seoContent(
            "<h1>Chess tournaments for money</h1>" +
                "<p>Arena tournaments on $SITE_NAME: continuous pairing, live " +
                "standings and real prize pools — join a scheduled event or run " +
                "your own with a guaranteed prize fund.</p>",
        )

    private fun puzzlesBody() =
        seoContent(
            "<h1>Chess puzzles</h1>" +
                "<p>Solve tactics on $SITE_NAME with or without a stake.</p>" +
                "<ul>" +
                "<li>Free daily puzzle — one rated puzzle a day that keeps your day " +
                "streak and calibrates your puzzle rating.</li>" +
                "<li>Puzzle Duel — both players race the same puzzle; the first correct " +
                "solution wins.</li>" +
                "<li>Puzzle Race — everyone solves the same stream against the clock; " +
                "the podium splits the pot.</li>" +
                "<li>Target Rush — solve against the clock, three misses end the run; " +
                "reach the target to win.</li>" +
                "<li>Puzzle Tournament — solve as many puzzles as you can in the " +
                "window; the highest scores share the fund.</li>" +
                "</ul>",
        )

    // --- builders / helpers ---

    private fun buildHead(meta: HeadMeta): String {
        val canonical = "$origin${meta.path}"
        val ownImage = meta.ogImage?.takeIf { it.isNotBlank() }
        val image = ownImage ?: "$origin/$DEFAULT_OG_IMAGE"

        return buildString {
            appendLine(metaName("description", meta.description))
            appendLine(link("canonical", canonical))

            if (!meta.index) appendLine("""<meta name="robots" content="noindex">""")

            appendLine("<title>${esc(meta.title)}</title>")
            appendLine(metaProperty("og:site_name", SITE_NAME))
            appendLine(metaProperty("og:type", meta.ogType))
            appendLine(metaProperty("og:title", meta.title))
            appendLine(metaProperty("og:description", meta.description))
            appendLine(metaProperty("og:url", canonical))
            appendLine(metaProperty("og:locale", "en_US"))
            appendLine(metaProperty("og:image", image))

            // The card's own size, so a platform lays the preview out on the
            // first share instead of after fetching it (EG-847). Only for the
            // default card: a page's own image has a size of its own.
            if (ownImage == null) {
                appendLine(metaProperty("og:image:width", "1200"))
                appendLine(metaProperty("og:image:height", "630"))
                appendLine(metaProperty("og:image:alt", DEFAULT_OG_IMAGE_ALT))
            }

            appendLine(metaName("twitter:card", "summary_large_image"))
            appendLine(metaName("twitter:site", X_HANDLE))
            appendLine(metaName("twitter:title", meta.title))
            appendLine(metaName("twitter:description", meta.description))
            appendLine(metaName("twitter:image", image))

            if (meta.jsonLd != null) {
                appendLine("""<script type="application/ld+json">${meta.jsonLd}</script>""")
            }
        }
    }

    private fun profileDescription(profile: SeoProfile): String {
        val facts =
            buildList {
                add("Rating ${profile.rating}")

                if (profile.gamesCompleted > 0) add("${profile.gamesCompleted} games")

                if (!profile.country.isNullOrBlank()) add(profile.country)
            }.joinToString(" · ")

        val bio = profile.bio?.takeIf { it.isNotBlank() }?.trim()

        return if (bio != null) {
            "$facts — $bio"
        } else {
            "$facts. View ${profile.nickname}'s chess games and stats on $SITE_NAME."
        }
    }

    private fun profileJsonLd(
        profile: SeoProfile,
        url: String,
    ): String {
        val image =
            profile.avatarUrl
                ?.takeIf { it.isNotBlank() }
                ?.let { ""","image":${jsonString(it)}""" }
                ?: ""

        return """{"@context":"https://schema.org","@type":"ProfilePage",""" +
            """"mainEntity":{"@type":"Person","name":${jsonString(profile.nickname)},""" +
            """"url":${jsonString(url)}$image}}"""
    }

    /**
     * `sameAs` is what ties the site to its social profiles in a knowledge
     * panel: the same channels the front's footers link (`social_links.dart`).
     */
    private fun homeJsonLd(): String =
        """[{"@context":"https://schema.org","@type":"Organization","name":"$SITE_NAME",""" +
            """"url":${jsonString("$origin/")},"logo":${jsonString("$origin/icons/Icon-512.png")},""" +
            """"email":${jsonString(SUPPORT_EMAIL)},""" +
            """"sameAs":[${SOCIAL_PROFILES.joinToString(",") { jsonString(it) }}]},""" +
            """{"@context":"https://schema.org","@type":"WebSite","name":"$SITE_NAME",""" +
            """"url":${jsonString("$origin/")}}]"""

    private fun playerLink(nickname: String?): String {
        if (nickname.isNullOrBlank()) return ""

        return """<p><a href="/@${enc(nickname)}">${esc(nickname)}</a></p>"""
    }

    private fun seoContent(inner: String): String = """<div id="seo-content" style="$SR_ONLY">$inner</div>"""

    /** The stake as a human reads it. USDT carries no symbol, so it is named. */
    private fun stakeLabel(stake: BigDecimal): String =
        if (stake <= BigDecimal.ZERO) {
            "no stake"
        } else {
            "${stake.stripTrailingZeros().toPlainString()} USDT"
        }

    private fun variantLabel(variant: GameVariant): String = variant.name.lowercase().replace('_', ' ')

    private fun speedLabel(speed: Speed): String = speed.name.lowercase()

    private fun metaName(
        name: String,
        content: String,
    ): String = """<meta name="$name" content="${esc(content)}">"""

    private fun metaProperty(
        property: String,
        content: String,
    ): String = """<meta property="$property" content="${esc(content)}">"""

    private fun link(
        rel: String,
        href: String,
    ): String = """<link rel="$rel" href="${esc(href)}">"""

    private fun esc(value: String): String = HtmlUtils.htmlEscape(value)

    /** URL-encode a path segment (nickname/id) for use in an href or <loc>. */
    private fun enc(value: String): String = UriUtils.encodePathSegment(value, StandardCharsets.UTF_8)

    /** Decode a URL-encoded path segment received via X-Original-URI. */
    private fun decode(value: String): String = UriUtils.decode(value, StandardCharsets.UTF_8)

    /** JSON string literal with `<`/`>` escaped so a value can't break out of the `<script>`. */
    private fun jsonString(value: String): String =
        buildString {
            append('"')

            for (char in value) {
                when (char) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '<' -> append("\\u003c")
                    '>' -> append("\\u003e")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
                }
            }

            append('"')
        }

    private sealed interface SeoRoute {
        data object Home : SeoRoute

        data object Welcome : SeoRoute

        data object Players : SeoRoute

        data object Watch : SeoRoute

        data object Tournaments : SeoRoute

        data object Puzzles : SeoRoute

        data object Sponsors : SeoRoute

        data class Sponsor(
            val slug: String,
            val path: String,
        ) : SeoRoute

        data class Profile(
            val nickname: String,
            val path: String,
        ) : SeoRoute

        data class Game(
            val id: String,
            val path: String,
        ) : SeoRoute

        data class Content(
            val path: String,
            val page: ContentPage,
        ) : SeoRoute

        data class BlogPost(
            val slug: String,
            val path: String,
        ) : SeoRoute

        data class Other(
            val path: String,
        ) : SeoRoute
    }

    /** A public document or policy page: what its head and hidden body say. */
    private data class ContentPage(
        val title: String,
        val description: String,
        val video: PageVideo? = null,
    )

    /** A video a content page shows, as its VideoObject describes it. */
    private data class PageVideo(
        val name: String,
        val description: String,
        val thumbnailUrl: String,
        val uploadDate: String,
        val duration: String,
        val embedUrl: String,
        val watchUrl: String,
    )

    /** A blog post's head data, mirrored from the front's bundled posts. */
    private data class BlogPostMeta(
        val title: String,
        val summary: String,
        val publishedOn: String,
    )

    private data class HeadMeta(
        val title: String,
        val description: String,
        val path: String,
        val ogType: String = "website",
        val index: Boolean = true,
        val ogImage: String? = null,
        val jsonLd: String? = null,
    )

    internal companion object {
        const val SITE_NAME = "PlayInChess"

        const val SUPPORT_EMAIL = "info@playinchess.com"

        /** Our X account, the site a shared link's card is attributed to. */
        const val X_HANDLE = "@playinchess_com"

        /**
         * The link-preview card, served by the web client (EG-847). A new name
         * rather than new bytes under the old one, so the caches Facebook, X and
         * LinkedIn keep per URL miss it. The client must deploy it first.
         */
        const val DEFAULT_OG_IMAGE = "og-image-v2.png"

        const val DEFAULT_OG_IMAGE_ALT = "PlayInChess — live video chess, for money or for free"

        val SOCIAL_PROFILES =
            listOf(
                "https://www.facebook.com/playinchess",
                "https://x.com/playinchess_com",
                "https://www.linkedin.com/company/playinchess/",
            )

        /**
         * The explainer at the top of /fair-play (EG-887). Mirrors
         * `FairPlayVideo` in the Flutter repo's
         * `lib/src/features/user/domain/fair_play_video.dart`.
         */
        private val FAIR_PLAY_VIDEO =
            PageVideo(
                name = "How PlayInChess Works: Fair Play, Anti-Cheat & Payments",
                description =
                    "Chess for real stakes, where only the board decides. This video explains, honestly, " +
                        "how your money is held, how we fight cheating, where that protection ends",
                thumbnailUrl = "https://i.ytimg.com/vi/pwswQLXS2a8/maxresdefault.jpg",
                uploadDate = "2026-11-24T16:57:06-08:00",
                duration = "PT3M59S",
                embedUrl = "https://www.youtube-nocookie.com/embed/pwswQLXS2a8",
                watchUrl = "https://www.youtube.com/watch?v=pwswQLXS2a8",
            )

        /**
         * Mirrors `_contentPages` (plus `/variants`, `/careers`, `/contact` and
         * `/blog`) in the Flutter repo's `seo_meta_resolver.dart`: the same
         * title and description a browser shows once the app has booted.
         */
        private val CONTENT_PAGES =
            mapOf(
                // The PlayInChess Board's Kickstarter landing (EG-876).
                "kickstarter" to
                    ContentPage(
                        "PlayInChess Board — Coming to Kickstarter",
                        "A real chessboard that records every move and puts your over-the-board games on " +
                            "PlayInChess. Get notified at launch.",
                    ),
                // The PlayInChess Board's creator program (EG-875): public, so
                // creators can find it; the dashboard under it is not listed.
                "kickstarter/creators" to
                    ContentPage(
                        "Creator program — PlayInChess Board on Kickstarter",
                        "Chess creators: help launch the PlayInChess Board, the smart chessboard that records " +
                            "your over-the-board games. Get personal links and share a creator pool if the " +
                            "campaign is funded.",
                    ),
                "kickstarter/creators/terms" to
                    ContentPage(
                        "Creator program terms",
                        "The terms of the PlayInChess Board creator program: links, ad disclosure, how the " +
                            "creator pool is shared and paid.",
                    ),
                "promotions" to
                    ContentPage(
                        "Promotions",
                        "Live promotions on $SITE_NAME: play rated games, earn pawns and push " +
                            "them in the Pawn Promotion draw for prizes, with the odds and recent " +
                            "winners published.",
                    ),
                "variants" to
                    ContentPage(
                        "Chess variants guide",
                        "Every chess variant on $SITE_NAME — Classic, Crazyhouse, Chess960, " +
                            "King of the Hill, Three-check, Atomic, Antichess, Horde and Racing " +
                            "Kings — with its starting position, its rules and its time controls.",
                    ),
                "careers" to
                    ContentPage(
                        "Careers",
                        "Who builds $SITE_NAME, how we work, and how to get in touch about " +
                            "working with us.",
                    ),
                "contact" to
                    ContentPage(
                        "Contact us",
                        "How to reach $SITE_NAME: the live chat on the site, our email " +
                            "address, and how brands get in touch about sponsorship.",
                    ),
                "blog" to
                    ContentPage(
                        "Blog",
                        "News and notes from the team building $SITE_NAME, the chess " +
                            "platform played for real stakes.",
                    ),
                "terms" to
                    ContentPage(
                        "Terms of service",
                        "The terms of service for playing chess for stakes on $SITE_NAME: " +
                            "accounts, deposits and withdrawals, fair play, and what happens when " +
                            "the rules are broken.",
                    ),
                "privacy" to
                    ContentPage(
                        "Privacy policy",
                        "How $SITE_NAME collects, uses and protects your personal data — " +
                            "account details, verification documents, game records and video — " +
                            "and the rights you have over it.",
                    ),
                "fair-play" to
                    ContentPage(
                        "Fair play",
                        "How $SITE_NAME keeps money games fair: anti-cheat analysis of rated " +
                            "games, collusion checks between accounts, human review of flagged " +
                            "games and the right to appeal.",
                        video = FAIR_PLAY_VIDEO,
                    ),
                "eligible-jurisdictions" to
                    ContentPage(
                        "Where you can play",
                        "The countries and regions where you can play chess for stakes on " +
                            "$SITE_NAME, where only free play is open, and where the platform is " +
                            "not available.",
                    ),
            )

        /**
         * Mirrors `bundledBlogPosts` in the Flutter repo's
         * `lib/src/features/content/data/bundled_blog_posts.dart`: there is no
         * CMS, so a post published there is added here, by its slug.
         */
        private val BLOG_POSTS =
            mapOf(
                "how-playinchess-was-built" to
                    BlogPostMeta(
                        title = "How PlayInChess was built",
                        summary =
                            "From a sign-in sketch in November 2023 to live games, a wallet, " +
                                "tournaments, puzzles, sponsorship and fair play — the story of the " +
                                "platform, phase by phase, as its commit history tells it.",
                        publishedOn = "2026-11-19",
                    ),
            )

        /** The blog posts' paths, for the static sitemap. */
        val BLOG_POST_PATHS: List<String> get() = BLOG_POSTS.keys.map { "/blog/$it" }

        /** The content pages' paths, for the static sitemap. */
        val CONTENT_PAGE_PATHS: List<String> get() = CONTENT_PAGES.keys.map { "/$it" }

        const val SR_ONLY =
            "position:absolute;width:1px;height:1px;overflow:hidden;" +
                "clip:rect(0 0 0 0);clip-path:inset(50%);border:0;padding:0;margin:-1px"

        /** Single-segment paths that are app screens, so `/settings` is never a game. */
        /**
         * Every literal single-segment route the app declares, because `/:id` is
         * a catch-all: anything missing here resolves as a game id and serves
         * "Game not found" plus `noindex` — which is what `/welcome`, `/watch`
         * and the rest were doing.
         *
         * Source of truth: `lib/src/app/router/routes.dart` in the Flutter repo.
         * Adding a literal single-segment route there means adding it here.
         */
        val RESERVED_TOP_LEVEL =
            setOf(
                "players",
                "signin",
                "signup",
                "forgot-password",
                "reset-password",
                "add-funds",
                "emailconfirm",
                "settings",
                "tournament",
                "sponsor",
                "sponsors",
                // The brand's own private area. Never indexed, and never a game id.
                "brand",
                "404",
                "welcome",
                "watch",
                "play",
                "puzzles",
                "tournaments",
                "referrals",
                "notifications",
                "messages",
                "onboarding",
                "appeal",
                "eligible-jurisdictions",
                "wallet",
                // First segments of longer routes: `/join/{code}`, `/t/{code}`
                // and the admin area.
                "join",
                "t",
                "admin",
            )
    }
}
