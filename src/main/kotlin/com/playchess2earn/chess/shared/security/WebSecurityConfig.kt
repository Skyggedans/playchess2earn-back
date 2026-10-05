package com.playchess2earn.chess.shared.security

import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationEntryPoint
import com.playchess2earn.chess.shared.security.jwt.JwtAuthenticationFilter
import com.playchess2earn.chess.shared.security.oauth2.CustomOAuth2UserService
import com.playchess2earn.chess.shared.security.oauth2.GoogleOAuthResolver
import com.playchess2earn.chess.shared.security.oauth2.OAuth2AuthenticationFailureHandler
import com.playchess2earn.chess.shared.security.oauth2.OAuth2AuthenticationSuccessHandler
import com.playchess2earn.chess.shared.web.CorsProperties
import com.playchess2earn.chess.user.UserRole
import jakarta.servlet.DispatcherType
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.support.ChannelInterceptor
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
                // The jurisdiction wall is the first thing a blocked visitor sees,
                // before any account exists.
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
                authorize("/game/{gameId}/h2h", permitAll)
                authorize("/game/{gameId}/rounds", permitAll)
                authorize("/game/{gameId}/rounds/{roundNumber}", permitAll)
                authorize("/game/{gameId}/recording", permitAll)
                authorize("/game/{gameId}/rounds/{roundNumber}/recording", permitAll)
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
                // reads before they have an account at all. `packages` and
                // `placements` are literals and MUST precede `{slug}` — same
                // ordering trap as /tournaments/calendar and /referral/leaderboard
                // above.
                // Everything under /brands/** is the private side and falls to
                // the authenticated catch-all, so it needs no entry here.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors/packages"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors/placements"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/sponsors/{slug}"), permitAll)
                // Counters, not identity. Both answer 204 for any slug, so
                // neither can be used to probe which brands exist.
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/sponsors/{slug}/visit"), permitAll)
                authorize(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/sponsors/{slug}/perk/copy"), permitAll)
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
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/admin/withdrawals"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/withdrawals/{id}/approve"),
                    hasAuthority(UserRole.ADMIN.name),
                )
                authorize(
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/admin/withdrawals/{id}/reject"),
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
                authorize("/ws/**", permitAll)
                authorize("/oauth2/authorization/**", permitAll)
                authorize("/login/oauth2/code/**", permitAll)
                authorize(anyRequest, authenticated)
            }
            oauth2Login {
                authorizationEndpoint {
                    authorizationRequestResolver = resolver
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
 */
internal fun buildMessageAuthorization(messages: MessageMatcherDelegatingAuthorizationManager.Builder): AuthorizationManager<Message<*>> =
    messages
        // Public topics use trailing wildcards so they also cover the
        // frontend client's companion error queue (<topic>/errors) — an
        // anonymous SUBSCRIBE to a non-permitted destination gets an
        // ERROR frame that closes the whole STOMP connection.
        // The in-game chat rooms (players and spectators) live under
        // /topic/game/** so they are covered here; sending to /app/game/**
        // falls through to the USER-authority rule below.
        .simpDestMatchers("/topic/game/**")
        .permitAll()
        .simpDestMatchers("/topic/games/live/**")
        .permitAll()
        // The players catalog's presence ticker. Public because /players is,
        // and a signed-out visitor browses the same board. It carries only
        // what the board already shows them -- see PlayerPresenceBroadcaster,
        // which is where the decision about *what* goes on it is enforced.
        .simpDestMatchers("/topic/players/**")
        .permitAll()
        .simpDestMatchers("/topic/lobby/**")
        .permitAll()
        // The arena scoreboard, watchable by a guest. It carries public data
        // only — no prize, entry fee or pairing — which is why the viewer's
        // own row travels on /topic/user/{id}/tournament instead.
        .simpDestMatchers("/topic/tournament/**")
        .permitAll()
        .simpDestMatchers("/topic/notification/**")
        .permitAll()
        .simpDestMatchers("/topic/event/**")
        .permitAll()
        .simpDestMatchers("/user/queue/errors")
        .permitAll()
        .simpDestMatchers("/app/connect")
        .permitAll()
        .simpDestMatchers("/app/message/event")
        .hasAuthority("ADMIN")
        // Per-user channels (running games, notifications) carry private data
        // and are plain topics, so without this any authenticated user could
        // SUBSCRIBE to another user's /topic/user/{id}/... and eavesdrop. Allow
        // only when {userId} matches the subscriber's own id.
        .simpDestMatchers("/topic/user/{userId}/**")
        .access(ownUserDestination())
        // Private 1:1 chat is broadcast per recipient on this topic; without a
        // rule any USER could subscribe to another user's and eavesdrop. Allow
        // only the owner — match either email or nickname, since the recipient
        // key convention isn't fixed (the topic is server-broadcast only).
        .simpDestMatchers("/topic/message/chat/private/{username}")
        .access(ownChatDestination())
        .simpTypeMatchers(
            SimpMessageType.SUBSCRIBE,
            SimpMessageType.MESSAGE,
        ).hasAuthority("USER")
        .simpTypeMatchers(
            SimpMessageType.CONNECT,
            SimpMessageType.UNSUBSCRIBE,
            SimpMessageType.DISCONNECT,
            SimpMessageType.HEARTBEAT,
        ).permitAll()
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
 * Grants a private-chat topic only to its owner — the `{username}` path
 * variable must match the subscriber's email or nickname. Anonymous /
 * non-UserPrincipal principals are denied.
 */
private fun ownChatDestination(): AuthorizationManager<MessageAuthorizationContext<*>> =
    AuthorizationManager { authentication, context ->
        val principal = authentication.get()?.principal as? UserPrincipal
        val name = context.variables["username"]
        val ok = principal != null && (name == principal.username || name == principal.user.nickname)

        AuthorizationDecision(ok)
    }
