package com.playchess2earn.chess.shared.security

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.web.context.WebApplicationContext

/**
 * The HTTP rules as a decision table: what a signed-out visitor may reach.
 *
 * The STOMP side has had its table for a while (WebSocketMessageAuthorizationTest);
 * this is the REST side's. Rules match in order, so a literal registered after
 * a pattern that also matches it is dead code that reads as protection — the
 * trap `/referral/leaderboard` and `/tournaments/calendar` already document.
 * A row here is what holds a route open, or shut, whatever order the file
 * ends up in.
 *
 * No controller is mounted. A request the chain lets through ends in a 404;
 * a refused one is the 401 the client reacts to by asking the visitor to sign
 * in.
 */
@SpringJUnitWebConfig(WebSecurityTestContext::class)
class WebSecurityConfigTest {
    @Autowired
    private lateinit var context: WebApplicationContext

    private lateinit var mvc: MockMvc

    @BeforeEach
    fun setUp() {
        mvc = securedMvc(context)
    }

    private fun anonymousStatus(
        method: String,
        path: String,
    ): Int =
        mvc
            .perform(request(HttpMethod.valueOf(method), path))
            .andReturn()
            .response.status

    @ParameterizedTest(name = "a guest may {0} {1}")
    @MethodSource("publicRoutes")
    fun `the public routes are open to a signed-out visitor`(
        method: String,
        path: String,
    ) {
        // Through the chain to a dispatcher with nothing mounted.
        assertThat(anonymousStatus(method, path)).isEqualTo(404)
    }

    @ParameterizedTest(name = "a guest may not {0} {1}")
    @MethodSource("signedInRoutes")
    fun `the private routes ask a signed-out visitor to sign in`(
        method: String,
        path: String,
    ) {
        assertThat(anonymousStatus(method, path)).isEqualTo(401)
    }

    private fun statusAs(
        path: String,
        vararg roles: String,
    ): Int =
        mvc
            .perform(request(HttpMethod.GET, path).signedInAs(*roles))
            .andReturn()
            .response.status

    /**
     * `/admin` has no blanket rule, so every admin route is listed one by one
     * and an unlisted one is open to any signed-in player. The brands waiting
     * for review are the admin page's whole queue (EG-608).
     */
    @ParameterizedTest(name = "{0} may read /admin/sponsors/pending: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin reads the queue of brands waiting for review`(
        role: String,
        open: Boolean,
    ) {
        // Through to a dispatcher with nothing mounted, or turned back.
        assertThat(statusAs("/admin/sponsors/pending", "USER", role)).isEqualTo(if (open) 404 else 403)
    }

    /** Test money for the stand (EG-709): a player crediting themselves would make every stake meaningless. */
    @ParameterizedTest(name = "{0} may credit test money: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin credits test money`(
        role: String,
        open: Boolean,
    ) {
        val status =
            mvc
                .perform(request(HttpMethod.POST, "/admin/test-money/credit").signedInAs("USER", role))
                .andReturn()
                .response.status

        assertThat(status).isEqualTo(if (open) 404 else 403)
    }

    /** Locking an account by hand, as a FREEZE or a BAN (EG-782): a player locking a rival would be a weapon. */
    @ParameterizedTest(name = "{0} may lock an account: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin locks an account`(
        role: String,
        open: Boolean,
    ) {
        val status =
            mvc
                .perform(request(HttpMethod.POST, "/admin/account-locks").signedInAs("USER", role))
                .andReturn()
                .response.status

        assertThat(status).isEqualTo(if (open) 404 else 403)
    }

    /**
     * An appellant's evidence files (EG-783) are a stranger's uploads about a
     * live case: an admin downloads them, never a player and never the
     * Tribunal panel, which is made of players.
     */
    @ParameterizedTest(name = "{0} may open an appeal's files: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin opens the files attached to an appeal`(
        role: String,
        open: Boolean,
    ) {
        assertThat(statusAs("/admin/tribunal/appeals/2/attachments/31/url", "USER", role)).isEqualTo(if (open) 404 else 403)
        assertThat(statusAs("/admin/tribunal/appeals/2/attachments", "USER", role)).isEqualTo(if (open) 404 else 403)
    }

    /**
     * The withdrawal review (EG-862): which accounts share a wallet address,
     * and where a player's money came from (EG-861), are other people's
     * wallets and deposits. A wildcard, so an endpoint added there later is
     * closed until somebody opens it.
     */
    @ParameterizedTest(name = "{0} may read the withdrawal review: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin reads the shared wallet addresses and a withdrawal's funding`(
        role: String,
        open: Boolean,
    ) {
        assertThat(statusAs("/admin/withdrawals/shared-addresses", "USER", role)).isEqualTo(if (open) 404 else 403)
        assertThat(statusAs("/admin/withdrawals/5/funding", "USER", role)).isEqualTo(if (open) 404 else 403)
    }

    /**
     * The promotions engine's admin side (EG-815): a player publishing a
     * campaign, or editing its odds, would be paying themselves.
     */
    @ParameterizedTest(name = "{0} may run promotions: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin creates, edits, publishes, closes and reads the stats of a promotion`(
        role: String,
        open: Boolean,
    ) {
        val expected = if (open) 404 else 403

        listOf(
            HttpMethod.GET to "/admin/promotions",
            HttpMethod.POST to "/admin/promotions",
            HttpMethod.GET to "/admin/promotions/3",
            HttpMethod.PUT to "/admin/promotions/3",
            HttpMethod.POST to "/admin/promotions/3/activate",
            HttpMethod.POST to "/admin/promotions/3/close",
            HttpMethod.GET to "/admin/promotions/3/stats",
        ).forEach { (method, path) ->
            val status =
                mvc
                    .perform(request(method, path).signedInAs("USER", role))
                    .andReturn()
                    .response.status

            assertThat(status).`as`("%s %s", method, path).isEqualTo(expected)
        }
    }

    /**
     * The Kickstarter campaign's admin side (EG-874): its status decides where
     * every creator's link sends people, and the sign-up export is a list of
     * email addresses.
     */
    @ParameterizedTest(name = "{0} may run the Kickstarter campaign: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin edits the Kickstarter campaign, reads its funnel and exports its sign-ups`(
        role: String,
        open: Boolean,
    ) {
        val expected = if (open) 404 else 403

        listOf(
            HttpMethod.GET to "/admin/kickstarter/campaign",
            HttpMethod.PUT to "/admin/kickstarter/campaign",
            HttpMethod.GET to "/admin/kickstarter/funnel",
            HttpMethod.GET to "/admin/kickstarter/subscriptions.csv",
            HttpMethod.GET to "/admin/kickstarter/creators",
            HttpMethod.POST to "/admin/kickstarter/creators/3/approve",
            HttpMethod.POST to "/admin/kickstarter/creators/3/reject",
            HttpMethod.PUT to "/admin/kickstarter/publications/3/verified",
            HttpMethod.GET to "/admin/kickstarter/tags.csv",
            HttpMethod.PUT to "/admin/kickstarter/results",
            HttpMethod.POST to "/admin/kickstarter/results/import",
            HttpMethod.GET to "/admin/kickstarter/pool",
            HttpMethod.POST to "/admin/kickstarter/payouts/generate",
            HttpMethod.PUT to "/admin/kickstarter/payouts/3",
            HttpMethod.GET to "/admin/kickstarter/payouts.csv",
            HttpMethod.GET to "/admin/kickstarter/content",
            HttpMethod.PUT to "/admin/kickstarter/content",
            HttpMethod.POST to "/admin/kickstarter/backers/import",
            HttpMethod.GET to "/admin/kickstarter/backers",
            HttpMethod.GET to "/admin/kickstarter/badge-tiers",
            HttpMethod.PUT to "/admin/kickstarter/badge-tiers",
        ).forEach { (method, path) ->
            val status =
                mvc
                    .perform(request(method, path).signedInAs("USER", role))
                    .andReturn()
                    .response.status

            assertThat(status).`as`("%s %s", method, path).isEqualTo(expected)
        }
    }

    /**
     * The paid-puzzle payout review queue (EG-824): an admin approves or
     * refuses winnings, never a player and never the Tribunal panel.
     */
    @ParameterizedTest(name = "{0} may review puzzle payouts: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin reviews puzzle payouts`(
        role: String,
        open: Boolean,
    ) {
        assertThat(statusAs("/admin/puzzle-payouts", "USER", role)).isEqualTo(if (open) 404 else 403)

        listOf("/admin/puzzle-payouts/4/approve", "/admin/puzzle-payouts/4/refuse").forEach { path ->
            val status =
                mvc
                    .perform(request(HttpMethod.POST, path).signedInAs("USER", role))
                    .andReturn()
                    .response.status

            assertThat(status).`as`(path).isEqualTo(if (open) 404 else 403)
        }
    }

    /**
     * Granting and revoking ADMIN and MODERATOR (EG-827): a player reaching
     * these would make themselves an admin.
     */
    @ParameterizedTest(name = "{0} may change roles: {1}")
    @MethodSource("pendingQueueCallers")
    fun `only an admin looks up accounts, grants and revokes roles and reads the role audit trail`(
        role: String,
        open: Boolean,
    ) {
        val expected = if (open) 404 else 403

        listOf(
            HttpMethod.GET to "/admin/users?nickname=mag",
            HttpMethod.GET to "/admin/users/role-changes",
            HttpMethod.GET to "/admin/users/5/roles",
            HttpMethod.PUT to "/admin/users/5/roles/ADMIN",
            HttpMethod.DELETE to "/admin/users/5/roles/MODERATOR",
        ).forEach { (method, path) ->
            val status =
                mvc
                    .perform(request(method, path).signedInAs("USER", role))
                    .andReturn()
                    .response.status

            assertThat(status).`as`("%s %s", method, path).isEqualTo(expected)
        }
    }

    companion object {
        @JvmStatic
        fun pendingQueueCallers(): List<Arguments> =
            listOf(
                Arguments.of("USER", false),
                Arguments.of("MODERATOR", false),
                Arguments.of("ADMIN", true),
            )

        /**
         * The sponsor read side: a brand page is a marketing surface that has
         * to render signed out, and the tier, placement and mission catalogs
         * are what a prospective sponsor reads before they have an account
         * (EG-599). A real brand's slug has to stay reachable next to the
         * literals. A game's LiveKit token is minted for a guest too: a
         * spectator subscribes to the board's cameras signed out (EG-639).
         */
        @JvmStatic
        fun publicRoutes(): List<Arguments> =
            listOf(
                Arguments.of("GET", "/sponsors"),
                Arguments.of("GET", "/sponsors/packages"),
                Arguments.of("GET", "/sponsors/placements"),
                Arguments.of("GET", "/sponsors/mission-templates"),
                Arguments.of("GET", "/sponsors/nordwing-aviation"),
                Arguments.of("POST", "/sponsors/nordwing-aviation/visit"),
                Arguments.of("POST", "/sponsors/nordwing-aviation/perk/copy"),
                Arguments.of("POST", "/sponsors/beacon"),
                Arguments.of("GET", "/game/g1/recording/token"),
                Arguments.of("GET", "/game/g1/narrative"),
                // The live promotions and a campaign's page, with its odds and
                // winners, are what a guest reads before signing up (EG-815).
                Arguments.of("GET", "/crypto/network"),
                Arguments.of("GET", "/promotions"),
                Arguments.of("GET", "/promotions/3"),
                // The crowd's "Who wins?" split is drawn under every live board
                // of a page a guest can open (EG-870).
                Arguments.of("GET", "/tournaments/t1/votes"),
                // A creator's link, the campaign's state and the launch sign-up
                // are opened by people who have no account (EG-874).
                Arguments.of("GET", "/r/chessqueen-yt"),
                Arguments.of("GET", "/kickstarter/campaign"),
                Arguments.of("POST", "/kickstarter/subscriptions"),
                Arguments.of("POST", "/kickstarter/subscriptions/confirm"),
                Arguments.of("POST", "/kickstarter/creators"),
                Arguments.of("POST", "/kickstarter/creators/confirm"),
                Arguments.of("GET", "/kickstarter/page"),
                Arguments.of("POST", "/kickstarter/poll/vote"),
                Arguments.of("GET", "/kickstarter/backers"),
            )

        /**
         * The brand's own side. The same catalog is served here to a signed-in
         * brand, and the public copy must not have opened this one too. The
         * campaign builder's events (EG-605) are a brand's private list and
         * its spending, never a guest's. A prize winner's media consents
         * (EG-604) are asked of, given and withdrawn by that signed-in player,
         * and the brand's list of who agreed is its members' alone. A game's
         * recording shows the players' cameras and screens, and opens only to
         * an admin or the panel of an open case about it (EG-639), so a guest
         * is never handed one. A coach question is counted against the
         * asker's unlock of the round (EG-794, EG-807), so a guest cannot ask
         * one.
         */
        @JvmStatic
        fun signedInRoutes(): List<Arguments> =
            listOf(
                // Fair-play consent (EG-825): a player's own, never a guest's.
                Arguments.of("GET", "/fair-play/consent/@me"),
                Arguments.of("POST", "/fair-play/consent"),
                Arguments.of("DELETE", "/fair-play/consent/PROCTORING"),
                // A vote is one per account, so a guest cannot cast one (EG-870).
                Arguments.of("POST", "/tournaments/t1/boards/g1/vote"),
                // A bot game is the signed-in player's own (EG-882).
                Arguments.of("POST", "/bot-games"),
                // A creator's dashboard is their own numbers (EG-875).
                Arguments.of("GET", "/kickstarter/creators/me"),
                Arguments.of("POST", "/kickstarter/creators/me/publications"),
                // A personal share link is made for the account asking (EG-876).
                Arguments.of("POST", "/kickstarter/share-link"),
                // A backer links their own pledge, by a code mailed to it (EG-877).
                Arguments.of("GET", "/kickstarter/backer/me"),
                Arguments.of("POST", "/kickstarter/backer/link"),
                Arguments.of("POST", "/kickstarter/backer/link/confirm"),
                Arguments.of("PUT", "/kickstarter/backer/me/wall"),
                Arguments.of("GET", "/brands/mission-templates"),
                Arguments.of("GET", "/brands/nordwing-aviation"),
                Arguments.of("POST", "/sponsors/nordwing-aviation"),
                Arguments.of("GET", "/brands/nordwing-aviation/events/available"),
                Arguments.of("POST", "/brands/nordwing-aviation/campaigns/12/events"),
                Arguments.of("DELETE", "/brands/nordwing-aviation/campaigns/12/events/abc123"),
                Arguments.of("GET", "/missions/media-consents"),
                Arguments.of("POST", "/missions/media-consents"),
                Arguments.of("GET", "/missions/consents"),
                Arguments.of("DELETE", "/missions/consents/41"),
                Arguments.of("GET", "/brands/nordwing-aviation/consents"),
                Arguments.of("GET", "/game/g1/recording"),
                Arguments.of("GET", "/game/g1/rounds/2/recording"),
                Arguments.of("GET", "/tribunal/appeals/2/attachments"),
                Arguments.of("POST", "/tribunal/appeals/2/attachments"),
                // A player's own challenges, either way (EG-800). Neither is
                // caught by the open `/lobby/{id}` rule: it is one segment.
                Arguments.of("GET", "/lobby/challenges/incoming"),
                Arguments.of("GET", "/lobby/challenges/outgoing"),
                Arguments.of("POST", "/game/g1/coach"),
                // The paid AI analysis (EG-807): a player's own credits,
                // purchases and unlocks. The recap stays open and answers a
                // guest LOCKED.
                Arguments.of("GET", "/analysis/credits"),
                Arguments.of("POST", "/analysis/credits/purchase"),
                Arguments.of("GET", "/game/g1/analysis/unlock"),
                Arguments.of("POST", "/game/g1/analysis/unlock"),
                // A player's own progress, and the draw itself (EG-815): the
                // open campaign page must not have opened these. The bonus
                // balance is the player's own money.
                Arguments.of("GET", "/promotions/3/progress"),
                Arguments.of("POST", "/promotions/3/attempts"),
                Arguments.of("GET", "/promotions/3/attempts/8"),
                Arguments.of("POST", "/promotions/3/attempts/8/steps"),
                Arguments.of("POST", "/promotions"),
                Arguments.of("GET", "/bonuses"),
                // The admin roles page (EG-827).
                Arguments.of("GET", "/admin/users"),
                Arguments.of("GET", "/admin/users/role-changes"),
                Arguments.of("GET", "/admin/users/5/roles"),
                Arguments.of("PUT", "/admin/users/5/roles/ADMIN"),
                Arguments.of("DELETE", "/admin/users/5/roles/ADMIN"),
            )
    }
}
