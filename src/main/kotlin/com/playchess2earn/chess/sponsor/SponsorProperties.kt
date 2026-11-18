package com.playchess2earn.chess.sponsor

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration

/**
 * The switches and ceilings around brand money, and the tier catalog.
 *
 * [enforce] defaults to **false** and is ANDed with `money.enforce`, the same
 * shape `tournament.paid-enabled` uses. With either off a brand may still be
 * attached to an event — the header, the badge and the sponsor page all work —
 * but no money moves and the boost is quietly zeroed rather than refused. A
 * stale tab must not become a 500.
 *
 * The tiers are served from here rather than hardcoded in the client because
 * the server has to price a purchase anyway, and one source beats two. Changing
 * what is on offer is then a config change, not a deploy.
 */
@ConfigurationProperties(prefix = "sponsor")
data class SponsorProperties(
    val enforce: Boolean = false,

    /**
     * Service fee on a campaign, in basis points, charged on the budget the
     * brand commits. Set to 0 and the whole fee path goes inert — no escrow, no
     * transaction, no campaign-level hold — so the feature can ship dark.
     *
     * Never applied to the prize boost itself: that is the brand's money on its
     * way to a player, and `TournamentPrizes` is explicit that it is not the
     * house's revenue.
     */
    val platformFeeBps: Int = 1000,

    val minEventBoost: BigDecimal = BigDecimal("50"),
    val maxEventBoost: BigDecimal = BigDecimal("25000"),
    val maxCampaignBudget: BigDecimal = BigDecimal("100000"),

    val maxMembers: Int = 20,

    /**
     * How often one mission's fund meter may be pushed to its holders.
     *
     * Only the meter: a mission that has run out or ended is pushed whatever
     * this says. Ten seconds is short enough that a player watching the number
     * sees it move and long enough to cap a popular mission's frames at one
     * per mission per window rather than one per holder per promise (EG-626).
     */
    val missionFundPushWindow: Duration = Duration.ofSeconds(10),

    /**
     * The anti-farm floor a mission gets when the brand does not set one.
     *
     * The design asks for reputation ≥ 60 and an account at least a week old.
     * The platform's default reputation is 80, so 60 is a real filter rather
     * than a formality — a fresh multi-account does not even see money missions.
     * Dials rather than constants because a brand may want stricter, and the
     * values that governed a mission are copied onto its row so a change here
     * cannot move the goalposts under one that is already running.
     */
    val missionMinReputation: Int = 60,
    val missionMinAccountAgeDays: Int = 7,

    /**
     * How much watching one tick credits, and how much of it counts in a day.
     *
     * Sampling: a tick credits everybody present when it fires, so the slice
     * has to match the tick interval or the numbers lie. The daily cap is what
     * stops a mission paying for a tab left open overnight — decide it against
     * the reward, not against the tick.
     */
    val watchTickMinutes: Int = 1,
    val watchDailyCapMinutes: Int = 120,

    /**
     * How often the sampler fires, in milliseconds.
     *
     * Read by `MissionWatchSchedule` through `${'$'}{sponsor.watch-tick-ms}` rather
     * than from here, because Spring resolves a schedule's interval before any
     * bean exists. Keep the two in step: the slice credited must equal the
     * interval or "minutes" stops meaning minutes.
     */
    val watchTickMs: Long = 60_000,

    /**
     * Whether a brand may buy a mission that pays for consent to be marketed
     * to.
     *
     * **Off by default, and deliberately.** Everything else here is a switch
     * about money; this one is a switch about whether we ask players to sell
     * their contact details, and whether consent paid for is freely given is a
     * question for a lawyer rather than for this file. Turning it on is a
     * decision somebody has to take on the record.
     */
    val consentMissionsEnabled: Boolean = false,

    /** The wording players agree to, and the version stamped on the record. */
    val consentTextVersion: String = "2026-11-16",

    /**
     * The version stamped on a prize winner's consent to be named by a brand
     * (EG-604): the winner badge and the name in media. Its own number, apart
     * from [consentTextVersion], because those two sentences and the paid
     * newsletter one change on their own schedules.
     */
    val mediaConsentTextVersion: String = "2026-11-16",

    /**
     * Salts the visitor hash so a stored key cannot be reversed to an IP by
     * anybody who does not also have the configuration. Mirrors
     * `referral.visitor-key-salt`.
     */
    val visitorKeySalt: String = "pc2e-sponsor-visits",
    /**
     * How long one viewer's impression, or click, of one brand's placement
     * stays counted once (EG-785). A reload inside it is not a second
     * impression; the same viewer half an hour later is.
     */
    val beaconRepeatWindowMinutes: Long = 30,
    /** Beacons one viewer may send a minute before the rest are dropped. */
    val beaconMaxPerMinute: Long = 120,
    /** Beacons the whole platform takes a minute: the ceiling against rotated addresses. */
    val beaconGlobalMaxPerMinute: Long = 30_000,

    /** 512 KiB. Sits inside Boot's 1 MB multipart default, so no config change. */
    val logoMaxBytes: Long = 524_288,

    /**
     * No SVG. Blobs land in a public-read bucket served from our own origin, and
     * an SVG carrying a `<script>` is then stored XSS.
     */
    /**
     * No WebP: the JVM ships no reader for it, so a valid WebP logo was sniffed
     * as genuine and then refused as unreadable — the format was advertised and
     * never once accepted.
     */
    val logoContentTypes: List<String> = listOf("image/png", "image/jpeg"),

    val logoMaxDimension: Int = 2048,

    /** Slugs that would collide with a route or read as official. */
    val slugReserved: List<String> = listOf(
        "admin", "api", "brand", "brands", "new", "packages", "placements", "playchess2earn", "playinchess",
        "pc2e", "official", "sponsor", "sponsors", "support", "system", "mission-templates",
    ),

    val packages: List<SponsorPackage> = defaultPackages(),
    val placements: List<SponsorPlacement> = defaultPlacements(),
) {
    /** The fee on [budget], rounded the way money is rounded everywhere here. */
    fun feeOn(budget: BigDecimal): BigDecimal =
        budget
            .multiply(BigDecimal(platformFeeBps))
            .divide(BigDecimal(10_000))
            .setScale(2, java.math.RoundingMode.HALF_UP)

    /** The tier called [id], or null when the catalog has no such tier (any more). */
    fun packageOf(id: String?): SponsorPackage? = id?.let { packages.firstOrNull { tier -> tier.id == it } }

    private companion object {
        /**
         * The three tiers from the design. Only [SponsorPackage.selfServe] ones
         * carry a working "Start now"; the rest are a conversation, because
         * what they promise is not built yet and a button that sells it would
         * be a lie told for money.
         *
         * Series Partner went self-serve with EG-606, once its list stopped
         * selling the branded Puzzle of the Day, a placement that is planned,
         * not built. Its "month" is the campaign's 30-day term, not a
         * subscription: nothing renews.
         */
        fun defaultPackages(): List<SponsorPackage> = listOf(
            SponsorPackage(
                id = "event",
                name = "Event Sponsor",
                fromUsd = BigDecimal("500"),
                per = "event",
                selfServe = true,
                minBudget = BigDecimal("500"),
                features = listOf(
                    "Branded tournament header & lobby badge",
                    "Pinned row in the sponsored table",
                    "Prize-fund contribution in escrow",
                    "Listing on your sponsor page",
                    "Results recap with brand mention",
                ),
            ),
            SponsorPackage(
                id = "series",
                name = "Series Partner",
                fromUsd = BigDecimal("2500"),
                per = "month",
                featured = true,
                selfServe = true,
                minBudget = BigDecimal("2500"),
                periodDays = 30,
                features = listOf(
                    "Everything in Event Sponsor",
                    "Named weekly arena",
                    "Promo-code rewards for participants",
                    "Puzzle missions for your players",
                    "30-day campaign term",
                    "Analytics dashboard & code tracking",
                ),
            ),
            SponsorPackage(
                id = "title",
                name = "Title Partner",
                fromUsd = null,
                per = null,
                features = listOf(
                    "Everything in Series Partner",
                    "Board watermark in sponsored games",
                    "“Presented by” bar on broadcasts",
                    "Winner profile badges",
                    "Homepage placement & account manager",
                ),
            ),
        )

        /**
         * Nine placements, in the order the board draws them: what is built
         * first, the roadmap after, and the dashboard last because the client
         * draws it a row wide, and a wide tile closes a grid rather than
         * splitting one. Order is part of the contract — the client renders
         * the list as sent and skips any id it has no words for.
         *
         * `promoCodes` is live on the strength of what exists: a copy-counted
         * code on the brand page and a per-player pool paid by the quiz
         * mission. `winnerBadge` is live since the profile carries a sponsor's
         * winner badge (EG-763), so it sits with the built ones (EG-779).
         * Board watermark, puzzle and broadcast are not built, and saying so is
         * the point of the flag.
         */
        fun defaultPlacements(): List<SponsorPlacement> = listOf(
            SponsorPlacement(id = "tournamentBranding", live = true),
            SponsorPlacement(id = "tournamentSidebar", live = true),
            SponsorPlacement(id = "sponsorPage", live = true),
            SponsorPlacement(id = "promoCodes", live = true),
            SponsorPlacement(id = "winnerBadge", live = true),
            SponsorPlacement(id = "boardWatermark"),
            SponsorPlacement(id = "puzzle"),
            SponsorPlacement(id = "broadcast"),
            SponsorPlacement(id = "dashboard", live = true),
        )
    }
}

/**
 * One tier on the packages page.
 *
 * [selfServe] is the honest bit. A tier whose features are not built cannot
 * offer a self-serve purchase, so it renders as "Talk to us" and the client has
 * one flag to branch on rather than a hardcoded list of which tier is real.
 */
data class SponsorPackage(
    val id: String,
    val name: String,
    /** Null means "Custom" — priced in a conversation. */
    val fromUsd: BigDecimal? = null,
    /** "event", "month", or null when there is no unit to price by. */
    val per: String? = null,
    val featured: Boolean = false,
    val selfServe: Boolean = false,
    val features: List<String> = emptyList(),
    /**
     * The least a campaign on this tier may launch with, prize boosts plus
     * missions together; null for no floor. Checked at launch
     * ([SponsorCampaignBlocker.BELOW_PACKAGE_MINIMUM]), not at create, so a
     * draft can be saved while the brand is still adding it up.
     */
    val minBudget: BigDecimal? = null,
    /**
     * How many days a campaign on this tier runs from its launch; null for no
     * term. Written onto the campaign as `ends_at` when it launches.
     */
    val periodDays: Int? = null,
)

/**
 * One place a brand shows up, on the placements board.
 *
 * [id] is the client's i18n key stem (`tournamentBranding`, `promoCodes`, …)
 * and is never shown raw. [live] defaults to false: being built is the claim
 * that has to be made explicitly, the same way [SponsorPackage.selfServe] is.
 */
data class SponsorPlacement(
    val id: String,
    val live: Boolean = false,
)
