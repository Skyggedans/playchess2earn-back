package com.playchess2earn.chess.shared.security

import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationEntryPoint
import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationFilter
import com.playchess2earn.chess.shared.security.oauth2.CustomOAuth2UserService
import com.playchess2earn.chess.shared.security.oauth2.GoogleOAuthResolver
import com.playchess2earn.chess.shared.security.oauth2.OAuth2AuthenticationFailureHandler
import com.playchess2earn.chess.shared.security.oauth2.OAuth2AuthenticationSuccessHandler
import com.playchess2earn.chess.shared.security.oauth2.RedisOAuth2AuthorizationRequestRepository
import com.playchess2earn.chess.shared.web.CorsProperties
import com.playchess2earn.chess.shared.web.ResponseHeaders
import com.playchess2earn.chess.user.UserRole
import jakarta.servlet.DispatcherType
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.messaging.support.NativeMessageHeaderAccessor
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.annotation.web.socket.EnableWebSocketSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.messaging.access.intercept.MessageAuthorizationContext
import org.springframework.security.messaging.access.intercept.MessageMatcherDelegatingAuthorizationManager
import org.springframework.security.messaging.util.matcher.MessageMatcher
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.DispatcherTypeRequestMatcher
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import org.springframework.web.cors.UrlBasedCorsConfigurationSource

@Configuration
@EnableWebSecurity
@EnableWebSocketSecurity
class WebSecurityConfig(
    private val corsProps: CorsProperties,
    private val customOAuth2UserService: CustomOAuth2UserService,
    private val authSuccessHandler: OAuth2AuthenticationSuccessHandler,
    private val authFailureHandler: OAuth2AuthenticationFailureHandler,
    private val jwtAuthenticationFilter: JwtAuthenticationFilter,
    private val entryPoint: JwtAuthenticationEntryPoint,
    private val resolver: GoogleOAuthResolver,
    private val authorizationRequests: RedisOAuth2AuthorizationRequestRepository,
) {
    @Bean
    fun filterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            anonymous {
                authorities = listOf(SimpleGrantedAuthority(UserRole.ANONYMOUS.name))
            }
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            authorizeHttpRequests {
                // Boot runs the security chain on the ERROR dispatch too, so an
                // unhandled exception re-enters here as an unauthenticated
                // request for /error and the catch-all `authenticated` rule below
                // turns any 500 into a 401. Clients then read that as an expired
                // session and sign the user out. Let the error dispatch through
                // so failures keep their real status.
                authorize(DispatcherTypeRequestMatcher(DispatcherType.ERROR), permitAll)
                // A streamed response (the coach's SSE answer, EG-794) ends in an
                // ASYNC dispatch of the same request. The JWT filter runs once
                // per request and skips it, so the dispatch arrives anonymous and
                // the catch-all below would refuse it after the stream was sent.
                // The request itself was authorised on its REQUEST dispatch.
                authorize(DispatcherTypeRequestMatcher(DispatcherType.ASYNC), permitAll)
                authorize("/", permitAll)
                // Actuator (health probes + Prometheus scrape). NB: keep /actuator
                // off the public Traefik routes / firewall it — it's for internal
                // probing and scraping, not external clients.
                authorize("/actuator/**", permitAll)
                authorize("/auth/*", permitAll)
                // Two segments, so the single-segment `/auth/*` above does NOT
                // cover them -- they would fall to the authenticated catch-all
                // and 401. Both are anonymous by definition: the challenge is
                // issued before anyone is authenticated, and redeeming it IS the
                // authentication.
                authorize("/auth/wallet/nonce", permitAll)
                authorize("/auth/wallet/verify", permitAll)
                // The maintenance wall answers guests too, and it is the ONE
                // endpoint that must survive an outage: refuse it and the client
                // can never learn why everything else is refusing it.
                authorize("/maintenance/status", permitAll)
                // Raising and lowering that wall. ADMIN only, and deliberately
                // exempt from the wall itself — otherwise the switch would be on
                // the inside of the door it locks.
                authorize("/admin/maintenance", hasAuthority(UserRole.ADMIN.name))
                // The journal of boot-time repairs and a dry run on demand: what a
                // deploy changed in the data, and what the next one would.
                authorize("/admin/backfills/**", hasAuthority(UserRole.ADMIN.name))
                // The event publications no resubmission could complete (EG-510):
                // what they carried, and deleting one for good.
                authorize("/admin/event-publications/**", hasAuthority(UserRole.ADMIN.name))
                // The jurisdiction wall is the first thing a blocked visitor sees,
                // before any account exists.
                // Which money the chains carry (EG-851): the test site's ribbon
                // shows before anyone signs in.
                authorize("/crypto/network", permitAll)
                authorize("/geo/status", permitAll)
                authorize("/geo/jurisdictions", permitAll)
                authorize("/geo/notify", permitAll)
                // Before the pattern below, which would otherwise swallow it:
                // `{gameId}` is one segment and so is `pgn`, and these matchers
                // ignore the method. The service refuses an anonymous caller
                // anyway, but a rule that only holds because of what a service
                // does elsewhere is not a rule anybody can read here.
                authorize("/game/pgn", authenticated)
                authorize("/game/{gameId}", permitAll)
                authorize("/game/{gameId}/analysis", permitAll)
                authorize("/game/{gameId}/narrative", permitAll)
                // The post-game coach answers signed-in players only: each
                // question is counted against the asker's unlock of the round
                // (EG-794, EG-807).
                authorize("/game/{gameId}/coach", authenticated)
                // The paid AI analysis (EG-807): a player's own credits, their
                // purchases from the wallet and their unlocks of a round. The
                // recap above stays open and answers a guest LOCKED.
                authorize("/game/{gameId}/analysis/unlock", authenticated)
                authorize("/analysis/credits", authenticated)
                authorize("/analysis/credits/purchase", authenticated)
                authorize("/game/{gameId}/h2h", permitAll)
                authorize("/game/{gameId}/rounds", permitAll)
                authorize("/game/{gameId}/rounds/{roundNumber}", permitAll)
                // A recording shows the players' cameras and screens: signed in
                // here, and the service lets in only an admin or the panel of
                // an open case about the game (RecordingAccess, EG-639).
                authorize("/game/{gameId}/recording", authenticated)
                authorize("/game/{gameId}/rounds/{roundNumber}/recording", authenticated)
                // The one open recording route: the LiveKit token is how a
                // signed-out spectator subscribes to the board's live cameras.
                // It mints access to the room, never to a stored video.
                authorize("/game/{gameId}/recording/token", permitAll)
                authorize("/chat/game/{gameId}", permitAll)
                authorize("/chat/game/{gameId}/spectators", permitAll)
                authorize("/chat/tournament/{tournamentId}", permitAll)
                authorize("/spectators/game/{gameId}", permitAll)
                // The Watch hub is watchable signed out, rail included.
                authorize("/games/highlights", permitAll)
                authorize("/games/live", permitAll)
                authorize("/webhooks/livekit", permitAll)
                authorize("/lobby", permitAll)
                authorize("/lobby/{id}", permitAll)
                authorize("/players", permitAll)
                authorize("/players/stats", permitAll)
                authorize("/players/top-earners", permitAll)
                // SEO fragments rendered for nginx SSI (see the `seo` module).
                authorize("/seo/head", permitAll)
                authorize("/seo/body", permitAll)
                // SEO discovery documents (nginx proxies these from the web origin).
                authorize("/robots.txt", permitAll)
                authorize("/sitemap.xml", permitAll)
                authorize("/sitemap-static.xml", permitAll)
                authorize("/sitemap-profiles.xml", permitAll)
                authorize("/sitemap-games.xml", permitAll)
                authorize("/sitemap-sponsors.xml", permitAll)
                // Public/self reads. NB: keep the string (method-agnostic) form —
                // the GET-scoped PathPatternRequestMatcher does NOT match the
                // literal `@me` segment, which 401'd GET /user/@me. The
                // frontend sends the JWT on PUT/DELETE /user/@me, so those hit
                // the real user; guarding them at the proxy/service is a separate
                // hardening if needed.
                authorize("/user/{nickname}", permitAll)
                authorize("/user/@me", permitAll)
                authorize("/user/avatar/{nickname}", permitAll)
                authorize("/user/password/reset", permitAll)
                authorize("/user/confirm", permitAll)
                authorize("/user/confirm/resend", permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/friends/{userId}"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/friends/{userId}/status"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/follows/{userId}/status"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/follows/{userId}/count"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/ratings"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/rating-history"), permitAll)
                // Same audience as the two above: the statistics panel is drawn
                // on a stranger's profile, and every figure in it is derived
                // from games that are already public.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/stats"), permitAll)
                // The days strip under the rating chart (EG-812): counts of
                // those same public games per day, nothing more.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/daily-activity"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/reputation"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/reputation/events"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/trophies"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/earnings"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/user/{userId}/activity"), permitAll)
                // Must precede the /referral/{code} rule below: rules match in
                // order, and the code pattern would otherwise swallow this path
                // and permitAll the leaderboard.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/referral/leaderboard"), authenticated)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/referral/{code}"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/referral/{code}/visit"), permitAll)
                // The mode catalog and the top-earners board are the only public
                // puzzle reads — the landing page shows both to guests. Every
                // other /puzzles path is covered by the authenticated catch-all,
                // including /puzzles/stats/@me, so the literal-`@me` matcher trap
                // documented above does not apply here.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/puzzles/demo"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/puzzles/modes"), permitAll)
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/puzzles/leaderboard"),
                    permitAll,
                )
                // The whole read side of tournaments is public: the lobby renders
                // for a guest and a shared tournament link has to land for one.
                // The literal `calendar` and `by-code` rules MUST precede the
                // `{tournamentId}` pattern — rules match in order, and the id
                // pattern would otherwise swallow both (same trap as
                // /referral/leaderboard above).
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/calendar"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/leaderboard"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/config"), permitAll)
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/by-code/{slug}"),
                    permitAll,
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/{tournamentId}/standings"),
                    permitAll,
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/{tournamentId}/boards"),
                    permitAll,
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/{tournamentId}/reach"),
                    permitAll,
                )
                // The crowd's "Who wins?" split under each live board (EG-870);
                // casting a call stays behind sign-in.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/{tournamentId}/votes"),
                    permitAll,
                )
                // The one anonymous read on an otherwise per-player controller: an
                // aggregate teaches a farm account nothing it could act on, and it
                // is drawn on a page a guest can already open.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/missions/summary"),
                    permitAll,
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tournaments/{tournamentId}"),
                    permitAll,
                )
                // The sponsor read side is public: a brand page is a marketing
                // surface that has to render for a signed-out visitor and be
                // crawlable, and the tier catalog is what a prospective sponsor
                // reads before they have an account at all; so is the mission
                // catalog (EG-599). `packages`, `placements` and
                // `mission-templates` are literals and MUST precede `{slug}` —
                // same ordering trap as /tournaments/calendar and
                // /referral/leaderboard above.
                // Everything under /brands/** is the private side and falls to
                // the authenticated catch-all, so it needs no entry here.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors/packages"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors/placements"), permitAll)
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors/mission-templates"),
                    permitAll,
                )
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors/{slug}"), permitAll)
                // Counters, not identity. Both answer 204 for any slug, so
                // neither can be used to probe which brands exist.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/sponsors/{slug}/visit"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/sponsors/{slug}/perk/copy"), permitAll)
                // The sponsor beacon (EG-785): impressions and clicks, 204 for
                // any batch, rate-limited and deduplicated in the service.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/sponsors/beacon"), permitAll)
                // Above the permitAll rules for /tribunal/**: the dossier is the
                // detector's full working, and the public case text is kept free
                // of numbers precisely so this can carry them.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tribunal/cases/{caseId}/dossier"),
                    hasAuthority(UserRole.MODERATOR.name),
                )
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tribunal/cases"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tribunal/archive"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tribunal/archive/{caseId}"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/tribunal/count"), permitAll)
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/tribunal/cases/{caseId}/vote"),
                    hasAuthority(UserRole.MODERATOR.name),
                )
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/user/password/change"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/user"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.PUT, "/complaint"), hasAuthority(UserRole.ADMIN.name))
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/games/cleanup"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Collusion findings carry crypto addresses, IP addresses and
                // browser strings. ADMIN only — never the Tribunal panel, which
                // is made of ordinary players. The panel gets its own
                // chess-only dossier below.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/collusion/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Identity documents are the most sensitive data this platform
                // holds. A wildcard rather than one line per method, and
                // deliberately unlike /admin/withdrawals below: an endpoint
                // added here later must be closed by default rather than open
                // until somebody remembers this file.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/kyc/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // An appellant's evidence files (EG-783): a wildcard for the
                // same reason as KYC's above. Never the Tribunal panel.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/tribunal/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Other people's wallets, deposits and payouts. A wildcard like
                // KYC's above: listed one by one, the shared-addresses read of
                // EG-844 was left open to any signed-in player (EG-862).
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/withdrawals"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/withdrawals/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Verifying a brand is a human decision — there is no KYB
                // provider in this stack. /admin/** has no blanket rule in this
                // file, so these two need their own entries or they would fall
                // to the plain `authenticated` catch-all.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/sponsors/{slug}/verify"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/sponsors/{slug}/reject"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Test money for the stand (EG-709); the route exists only behind
                // money.test-credits-enabled.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/test-money/credit"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Locking an account by hand, as a FREEZE or a BAN (EG-782). A
                // wildcard, as /admin/kyc/** is: a route added here later is
                // closed until somebody opens it.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/account-locks/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // The paid-puzzle payout review (EG-824): approving or refusing
                // somebody's winnings. A wildcard, closed by default like the
                // two above, and never the Tribunal panel.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/puzzle-payouts"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/puzzle-payouts/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // The admin page's queue of brands waiting for a person (EG-608).
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/admin/sponsors/pending"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Reading a brand's quiz copy before players see it. Same
                // reasoning as the two above, and the same trap: without these
                // three lines any signed-in player could approve it.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/admin/sponsors/quizzes/pending"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize(
                    PathPatternRequestMatcher
                        .withDefaults()
                        .matcher(HttpMethod.POST, "/admin/sponsors/quizzes/{missionId}/approve"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize(
                    PathPatternRequestMatcher
                        .withDefaults()
                        .matcher(HttpMethod.POST, "/admin/sponsors/quizzes/{missionId}/reject"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // The client's own error reports. Anonymous on purpose: a crash
                // on the sign-in page is the one nobody would otherwise hear
                // about, and permitAll is also what turns an expired bearer
                // token into an anonymous report rather than a 401 the client
                // would react to. Reading them back is admin-only, and once
                // more /admin/** has no blanket rule, so the second line is the
                // whole protection.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/client-errors"),
                    permitAll,
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/client-errors/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // The promotions engine (EG-815). The live list and a
                // campaign's page are read signed out, with odds and winners,
                // and carry the caller's progress once signed in. One segment
                // only: /promotions/{id}/progress and the draw itself fall to
                // the authenticated catch-all. Writing campaigns is ADMIN's,
                // by a wildcard so a route added later is closed by default;
                // `/**` matches the bare collection path too.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/promotions"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/promotions/{campaignId}"), permitAll)
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/promotions/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // Granting and revoking ADMIN and MODERATOR, the lookup that
                // finds the account and the audit trail (EG-827). A wildcard,
                // so a route added later is closed by default; `/**` matches
                // the bare `/admin/users` lookup too.
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/users/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                // The Kickstarter campaign (EG-874): a creator's link, the
                // campaign's state and the launch sign-up are for anyone, the
                // admin side by a wildcard so a route added later is closed.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/r/{tag}"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/kickstarter/campaign"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/kickstarter/subscriptions"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/kickstarter/subscriptions/confirm"), permitAll)
                // A creator applies and confirms without an account; the
                // dashboard under /kickstarter/creators/me falls to the
                // authenticated catch-all (EG-875).
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/kickstarter/creators"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/kickstarter/creators/confirm"), permitAll)
                // The landing's read and its poll take guests (EG-876); the Share
                // button's personal link is an account's and falls to the
                // authenticated catch-all.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/kickstarter/page"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/kickstarter/poll/vote"), permitAll)
                // The public backers wall (EG-877); linking a pledge is an
                // account's and falls to the authenticated catch-all.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/kickstarter/backers"), permitAll)
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher("/admin/kickstarter/**"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize("/ws/**", permitAll)
                authorize("/oauth2/authorization/**", permitAll)
                authorize("/login/oauth2/code/**", permitAll)
                authorize(anyRequest, authenticated)
            }
            oauth2Login {
                authorizationEndpoint {
                    authorizationRequestResolver = resolver
                    // In Redis, not the HTTP session: Google's callback may land
                    // on the other replica, or after a restart (EG-521). The
                    // login filter takes the same repository.
                    authorizationRequestRepository = authorizationRequests
                }
                userInfoEndpoint {
                    userService = customOAuth2UserService
                }
                authenticationSuccessHandler = authSuccessHandler
                // Without this, a refusal is a bare 401 on the callback URL and
                // the popup never returns to the app.
                authenticationFailureHandler = authFailureHandler
            }
            cors { }
            csrf { disable() }
            formLogin { disable() }
            exceptionHandling { authenticationEntryPoint = entryPoint }
            addFilterBefore<UsernamePasswordAuthenticationFilter>(jwtAuthenticationFilter)
        }

        return http.build()
    }

    /**
     * Who may do what on the STOMP socket; the rules are in
     * [buildMessageAuthorization].
     *
     * SEND goes to `/app` and nowhere else. The broker takes a client frame
     * for any destination that starts with `/topic` (the relay hands it to
     * Artemis, which fans it out to both replicas) and delivers it to every
     * subscriber exactly like a frame the server published. The server's own
     * publications never meet these rules: they go to brokerChannel, not
     * through clientInboundChannel. A client therefore addresses only the
     * application, where every controller checks what it is told. This is an
     * allow-list rather than a ban on the `/topic` tree, because the broker's
     * prefix test has no trailing slash and `/topicx` is a broker destination
     * too.
     *
     * SUBSCRIBE is the list of destinations the client follows, each rule
     * saying who may read it. Anything unlisted is refused rather than left to
     * an "any signed-in user" catch-all, which is what let a pattern
     * subscription read other users' personal topics. The list is a contract
     * with the client, held by WebSocketMessageAuthorizationTest: a refused
     * SUBSCRIBE is an ERROR frame that closes the whole socket and every
     * subscription on it.
     */
    @Bean
    fun messageAuthorizationManager(messages: MessageMatcherDelegatingAuthorizationManager.Builder): AuthorizationManager<Message<*>> =
        buildMessageAuthorization(messages)

    @Bean
    fun csrfChannelInterceptor(): ChannelInterceptor = object : ChannelInterceptor {}

    @Bean
    fun corsConfigurationSource(): CorsConfigurationSource {
        val corsConfiguration =
            CorsConfiguration().apply {
                allowedOrigins = corsProps.subdomains
                allowedMethods = listOf("*")
                allowedHeaders = listOf("*")
                // Named, not "*": with credentials on, a browser ignores a
                // wildcard here and the page sees none of them.
                exposedHeaders = ResponseHeaders.EXPOSED
                allowCredentials = true
            }

        val source =
            UrlBasedCorsConfigurationSource().apply {
                registerCorsConfiguration("/**", corsConfiguration)
            }

        return source
    }

    @Bean
    fun authenticationManager(configuration: AuthenticationConfiguration): AuthenticationManager = configuration.authenticationManager
}

/**
 * The STOMP rules, built on the builder Spring Security hands
 * [WebSecurityConfig.messageAuthorizationManager]. Kept outside the bean so a
 * test can build the same chain without a Spring context.
 *
 * The first matching rule decides. Every rule that reads a destination also
 * names its frame type: `simpDestMatchers` matches a SEND as readily as a
 * SUBSCRIBE, which is how `/topic` came to be open to SEND (EG-523).
 */
internal fun buildMessageAuthorization(messages: MessageMatcherDelegatingAuthorizationManager.Builder): AuthorizationManager<Message<*>> =
    messages
        // Before anything reads the destination: it must be a plain path, and
        // the frame must name it once.
        .matchers(UncheckableDestinationMatcher)
        .denyAll()
        // SEND: commands and chat lines, to the application, signed in.
        .simpMessageDestMatchers("/app/**")
        .hasAuthority(UserRole.USER.name)
        // Every other SEND, and ahead of the SUBSCRIBE rules: should one of
        // them ever lose its type, it still could not open a topic to SEND.
        .simpTypeMatchers(SimpMessageType.MESSAGE)
        .denyAll()
        // SUBSCRIBE: public topics use trailing wildcards so they also cover
        // the client's companion error topic (<topic>/errors). The in-game chat
        // rooms (players and spectators) live under /topic/game/**.
        .simpSubscribeDestMatchers("/topic/game/**")
        .permitAll()
        .simpSubscribeDestMatchers("/topic/games/live/**")
        .permitAll()
        // The players catalog's presence ticker. Public because /players is,
        // and a signed-out visitor browses the same board. It carries only
        // what the board already shows them -- see PlayerPresenceBroadcaster,
        // which is where the decision about *what* goes on it is enforced.
        .simpSubscribeDestMatchers("/topic/players/**")
        .permitAll()
        .simpSubscribeDestMatchers("/topic/lobby/**")
        .permitAll()
        // The arena scoreboard, watchable by a guest. It carries public data
        // only — no prize, entry fee or pairing — which is why the viewer's
        // own row travels on /topic/user/{id}/tournament instead.
        .simpSubscribeDestMatchers("/topic/tournament/**")
        .permitAll()
        .simpSubscribeDestMatchers("/topic/puzzle/session/**")
        .hasAuthority(UserRole.USER.name)
        // Per-user channels (running games, notifications, direct messages)
        // carry private data and are plain topics: only the owner may follow
        // them.
        .simpSubscribeDestMatchers("/topic/user/{userId}/**")
        .access(ownUserDestination())
        .simpTypeMatchers(SimpMessageType.SUBSCRIBE)
        .denyAll()
        .simpTypeMatchers(
            SimpMessageType.CONNECT,
            SimpMessageType.UNSUBSCRIBE,
            SimpMessageType.DISCONNECT,
            SimpMessageType.HEARTBEAT,
        ).permitAll()
        .anyMessage()
        .denyAll()
        .build()

/**
 * Grants access to a per-user topic destination only when the `{userId}` path
 * variable equals the authenticated user's own id, so a user can't subscribe
 * to (and eavesdrop on) another user's private channels. Anonymous /
 * non-UserPrincipal principals are denied.
 */
private fun ownUserDestination(): AuthorizationManager<MessageAuthorizationContext<*>> =
    AuthorizationManager { authentication, context ->
        val principal = authentication.get()?.principal as? UserPrincipal
        AuthorizationDecision(principal?.id?.toString() == context.variables["userId"])
    }

/**
 * A frame whose destination the rules after it could not vouch for.
 *
 * A destination with anything but letters, digits, `/`, `_` and `-`. The
 * rules compare destinations as strings, while a broker may read more into
 * one: SimpleBroker matches a subscription as an Ant pattern (`*`, `?`,
 * `{}`), Artemis as an address wildcard (`#`, `*`). Every destination the
 * client uses is made of slashes, alphanumeric ids and UUIDs.
 *
 * Or a destination header given twice. The rules read the first value, the
 * relay forwards every value to Artemis, and which one Artemis takes depends
 * on the STOMP version the client negotiated.
 */
private object UncheckableDestinationMatcher : MessageMatcher<Any> {
    private val plainPath = Regex("[A-Za-z0-9/_-]*")

    override fun matches(message: Message<out Any>): Boolean {
        val destination = SimpMessageHeaderAccessor.getDestination(message.headers)

        return destinationHeaderCount(message) > 1 || (destination != null && !plainPath.matches(destination))
    }

    private fun destinationHeaderCount(message: Message<*>): Int {
        @Suppress("UNCHECKED_CAST")
        val native = message.headers[NativeMessageHeaderAccessor.NATIVE_HEADERS] as? Map<String, List<String>>

        return native?.get(StompHeaderAccessor.STOMP_DESTINATION_HEADER)?.size ?: 0
    }
}
