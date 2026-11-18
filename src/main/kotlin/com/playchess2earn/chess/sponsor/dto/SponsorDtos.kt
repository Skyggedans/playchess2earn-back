package com.playchess2earn.chess.sponsor.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.tournament.EventClass
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.math.BigDecimal

/**
 * The brand as the world sees it.
 *
 * Deliberately narrow. No member list, no e-mail, no budget, no billing member,
 * no audit — the public page shows a company and its events, and everything the
 * private side knows stays on the private side. [SponsorMapper] is hand-written
 * for exactly this reason.
 *
 * The event list, the four headline numbers and the person behind the brand are
 * filled by the query service; a brand with none of them still renders.
 */
data class SponsorPublicDto(
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("about") val about: String?,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("verified") val verified: Boolean,
    /** "Aviation · travel" — the category, already humanised. */
    @param:JsonProperty("categoryLabel") val categoryLabel: String,
    @param:JsonProperty("sponsorSince") val sponsorSince: Long?,
    @param:JsonProperty("company") val company: SponsorCompanyDto,
    @param:JsonProperty("perk") val perk: SponsorPerkDto?,
    @param:JsonProperty("stats") val stats: SponsorStatsDto,
    @param:JsonProperty("live") val live: List<SponsorTournamentRowDto>,
    @param:JsonProperty("upcoming") val upcoming: List<SponsorTournamentRowDto>,
    @param:JsonProperty("past") val past: List<SponsorTournamentRowDto>,
    @param:JsonProperty("totalTournaments") val totalTournaments: Int,
    /** The member who runs the brand's events. Null before anybody is billing. */
    @param:JsonProperty("person") val person: SponsorPersonDto?,
)

/**
 * The four headline numbers, and every one of them exact.
 *
 * There is no impressions figure and no click-through rate. Nothing in this
 * backend counts a render, so the denominator for a CTR does not exist —
 * [playersReached] is what replaces it: a count of distinct entrants, which is
 * both measurable and the harder number to argue with.
 */
data class SponsorStatsDto(
    /** Contribution that actually reached a winner, summed over settled events. */
    @param:JsonProperty("addedToPrizePools") val addedToPrizePools: BigDecimal,
    @param:JsonProperty("tournamentsSponsored") val tournamentsSponsored: Int,
    @param:JsonProperty("playersReached") val playersReached: Long,
    @param:JsonProperty("biggestPrizePool") val biggestPrizePool: BigDecimal,
)

/** One of the brand's events. */
data class SponsorTournamentRowDto(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("speed") val speed: String,
    @param:JsonProperty("timeBaseMs") val timeBaseMs: Int,
    @param:JsonProperty("timeIncrementMs") val timeIncrementMs: Int,
    @param:JsonProperty("startsAt") val startsAt: Long,
    /** Epoch millis, like [startsAt]: a live row counts down to it, a past one ended then. */
    @param:JsonProperty("endsAt") val endsAt: Long,
    @param:JsonProperty("status") val status: String,
    /** An event for junior players (EG-602). */
    @param:JsonProperty("youth") val youth: Boolean,
    /**
     * `CASUAL`, `RATED` or `YOUTH`: youth first, then rated.
     *
     * The enum, not its name (EG-629): it is an enum on the card and on the
     * detail, and a String here was the one place the same value travelled
     * untyped. Jackson writes the name either way, so the wire is unchanged.
     */
    @param:JsonProperty("eventClass") val eventClass: EventClass,
    @param:JsonProperty("players") val players: Long,
    @param:JsonProperty("pool") val pool: BigDecimal,
    @param:JsonProperty("sponsorBoost") val sponsorBoost: BigDecimal,
    /** Set only once somebody has actually won it. */
    @param:JsonProperty("winnerNickname") val winnerNickname: String?,
    /** The winner's avatar; null when nobody has won it or the winner has none. */
    @param:JsonProperty("winnerAvatarUrl") val winnerAvatarUrl: String?,
)

/**
 * The person behind the brand.
 *
 * The billing member, because they are the one whose balance actually carries
 * the brand's money — "behind the sponsor" is a truer description of them than
 * of anybody else on the team. No e-mail: a public page is not a directory of
 * addresses. The name is no new disclosure: first and last name are already
 * public on every profile and in every game frame.
 */
data class SponsorPersonDto(
    /** The account behind the card — what the client's `POST /messages/conversations {userId}` takes. */
    @param:JsonProperty("userId") val userId: Long,
    @param:JsonProperty("nickname") val nickname: String,
    /** First and last name joined by a space; null when the profile has neither. */
    @param:JsonProperty("name") val name: String?,
    @param:JsonProperty("avatarUrl") val avatarUrl: String?,
    @param:JsonProperty("role") val role: String,
    /**
     * True only when the person takes messages from everyone. A visitor is not
     * their friend, so anything narrower means the DM guard would refuse the
     * message — and a "Message" button that ends in a refusal is worse than
     * none.
     */
    @param:JsonProperty("acceptsMessages") val acceptsMessages: Boolean,
)

/** The company facts card. */
data class SponsorCompanyDto(
    @param:JsonProperty("legalName") val legalName: String?,
    @param:JsonProperty("industry") val industry: String,
    @param:JsonProperty("headquarters") val headquarters: String?,
    @param:JsonProperty("website") val website: String?,
    /** True only for a hand-verified brand. The badge says "Verified by
     *  PlayInChess" — there is no KYB provider behind it. */
    @param:JsonProperty("verified") val verified: Boolean,
)

/**
 * The player perk.
 *
 * There is no `redemptions` field and there never will be one from here:
 * redemption happens at the merchant and we cannot observe it. What the brand
 * gets counted is copies of the code.
 */
data class SponsorPerkDto(
    @param:JsonProperty("code") val code: String,
    @param:JsonProperty("description") val description: String?,
    @param:JsonProperty("validUntil") val validUntil: Long?,
)

/** One row in the public brand directory. */
data class SponsorDirectoryEntryDto(
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("categoryLabel") val categoryLabel: String,
)

/**
 * One partnership tier.
 *
 * [selfServe] is what the client branches on: a tier whose features are not
 * built cannot offer a purchase, so it renders "Talk to us" instead of "Start
 * now". Hardcoding which tier is real in the client would leave the two
 * disagreeing the day a feature ships.
 */
data class SponsorPackageDto(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("name") val name: String,
    /** Null means "Custom" — priced in a conversation. */
    @param:JsonProperty("fromUsd") val fromUsd: BigDecimal?,
    @param:JsonProperty("per") val per: String?,
    @param:JsonProperty("featured") val featured: Boolean,
    @param:JsonProperty("selfServe") val selfServe: Boolean,
    @param:JsonProperty("features") val features: List<String>,
    /** The least prize boosts plus missions a campaign on this tier launches with; null for no floor. */
    @param:JsonProperty("minBudget") val minBudget: BigDecimal? = null,
    /** How many days a campaign on this tier runs from its launch; null for no term. */
    @param:JsonProperty("periodDays") val periodDays: Int? = null,
)

/**
 * One place a brand shows up.
 *
 * Only the id and the flag travel; the words for each placement are the
 * client's, keyed by [id], so a client without words for an id skips it.
 * [live] is what the client branches on: a placement that is not built renders
 * as "planned", never as the product. Hardcoding which placement is real in
 * the client would leave the two disagreeing the day a feature ships — the
 * same argument as [SponsorPackageDto.selfServe].
 */
data class SponsorPlacementDto(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("live") val live: Boolean,
)

/** A brand the caller acts for, as the `/brands` picker draws it. */
data class BrandSummaryDto(
    /** The brand's own team may know its id: a create request names it by id. */
    @param:JsonProperty("id") val id: Long,
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("myRole") val myRole: String,
    /** Whether this brand may fund anything right now, status and category agreeing. */
    @param:JsonProperty("canSpend") val canSpend: Boolean,
)

/** The private brand profile. */
data class BrandDto(
    @param:JsonProperty("id") val id: Long,
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("legalName") val legalName: String?,
    @param:JsonProperty("about") val about: String?,
    @param:JsonProperty("category") val category: String,
    @param:JsonProperty("categoryLabel") val categoryLabel: String,
    /**
     * ALLOWED / RESTRICTED / BLOCKED: compliance gate 1, the category. Gates
     * 2 (event class) and 3 (play integrity) ship too, gate 4 (winners' media
     * consent) ships with EG-604, and gate 5 is the escrow path itself. Only an
     * ALLOWED brand may sponsor a youth event.
     */
    @param:JsonProperty("categoryPolicy") val categoryPolicy: String,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("website") val website: String?,
    @param:JsonProperty("headquarters") val headquarters: String?,
    @param:JsonProperty("perkCode") val perkCode: String?,
    @param:JsonProperty("perkDescription") val perkDescription: String?,
    @param:JsonProperty("perkValidUntil") val perkValidUntil: Long?,
    @param:JsonProperty("verifiedAt") val verifiedAt: Long?,
    @param:JsonProperty("sponsorSince") val sponsorSince: Long?,
    @param:JsonProperty("canSpend") val canSpend: Boolean,
    @param:JsonProperty("myRole") val myRole: String,
    @param:JsonProperty("members") val members: List<BrandMemberDto>,
)

/**
 * One member.
 *
 * No e-mail. A brand's team list is not a directory of addresses, and the
 * nickname is enough to identify a teammate on a platform where the nickname is
 * the identity everywhere else.
 */
data class BrandMemberDto(
    @param:JsonProperty("userId") val userId: Long,
    @param:JsonProperty("nickname") val nickname: String,
    @param:JsonProperty("avatarUrl") val avatarUrl: String?,
    @param:JsonProperty("role") val role: String,
    @param:JsonProperty("isBilling") val isBilling: Boolean,
    @param:JsonProperty("acceptedAt") val acceptedAt: Long?,
)

/**
 * What a brand's money is doing.
 *
 * There is no standing company pool here, and the naming says so. Escrow sits
 * on [heldBy]'s own balance — a real, named person whose available balance
 * genuinely drops — because `MoneyService` knows only users, and a second
 * custody ledger for brands would stop `totalCustodyUsd()` being the answer to
 * "how much do we hold". The design draws a company pool; this is the honest
 * roll-up over it.
 */
data class SponsorBudgetDto(
    /** Committed to events that have not settled yet. */
    @param:JsonProperty("reserved") val reserved: BigDecimal,
    /** Reached a winner. */
    @param:JsonProperty("spent") val spent: BigDecimal,
    /** Came back — unfilled places and cancelled events. */
    @param:JsonProperty("refunded") val refunded: BigDecimal,
    /** The billing member's nickname. Null before anybody holds it. */
    @param:JsonProperty("heldBy") val heldBy: String?,
    /** Whether brand money is switched on at all right now. */
    @param:JsonProperty("moneyEnabled") val moneyEnabled: Boolean,
    @param:JsonProperty("maxEventBoost") val maxEventBoost: BigDecimal,
    @param:JsonProperty("minEventBoost") val minEventBoost: BigDecimal,
)

/**
 * The brand's dashboard, and every figure on it a count of something that
 * happened.
 *
 * Impressions and clicks are counted since EG-785 by the client's beacon, one
 * per viewer per placement per repeat window, so a rate now has a real
 * denominator. Until the first impression lands there is still none, and
 * [reasonNoRate] says so on the card rather than publishing a 0%.
 */
data class SponsorDashboardDto(
    /** Deduplicated per device per day. Inflatable, and gates nothing. */
    @param:JsonProperty("pageOpens") val pageOpens: Long,
    /** Copies of the promo code. Never redemptions — those happen at the merchant. */
    @param:JsonProperty("perkCopies") val perkCopies: Long,
    /** Distinct people who played one of the brand's events. Exact. */
    @param:JsonProperty("playersReached") val playersReached: Long,
    /** Every entry; the same person in three events counts three times. */
    @param:JsonProperty("tournamentJoins") val tournamentJoins: Long,
    @param:JsonProperty("tournamentsFunded") val tournamentsFunded: Int,
    @param:JsonProperty("spent") val spent: BigDecimal,
    /** Spend divided by distinct entrants. Null until either is non-zero. */
    @param:JsonProperty("costPerPlayer") val costPerPlayer: BigDecimal?,
    /** Page opens per day for the last seven days, oldest first, zeroes filled. */
    @param:JsonProperty("dailyOpens") val dailyOpens: List<Long>,
    /**
     * Why there is no [clickThroughRate], or null when there is one. Nullable
     * since EG-785: an older client reads a missing sentence as an empty one.
     */
    @param:JsonProperty("reasonNoRate") val reasonNoRate: String? = null,
    /**
     * Times one of the brand's placements was drawn for a viewer, one per
     * viewer per placement per repeat window (EG-785). Null from a server that
     * does not count them.
     */
    @param:JsonProperty("impressions") val impressions: Long? = null,
    /** Times a viewer followed one of those placements to the brand, deduplicated the same way. */
    @param:JsonProperty("clicks") val clicks: Long? = null,
    /** [clicks] over [impressions] as a fraction (0.031 is 3.1%), or null before the first impression. */
    @param:JsonProperty("clickThroughRate") val clickThroughRate: BigDecimal? = null,
)

/**
 * One batch from the client's sponsor beacon (EG-785): what it drew and what
 * was followed since its last flush. Twenty at most — the client flushes
 * well before that.
 */
data class SponsorBeaconBatchDto(
    @param:JsonProperty("events")
    @field:Size(max = 20, message = "length")
    @field:Valid
    val events: List<SponsorBeaconEventDto> = emptyList(),
)

/** One impression or click: the brand's slug, the placement's wire id and the kind. */
data class SponsorBeaconEventDto(
    @param:JsonProperty("brand")
    @field:Size(max = 80, message = "length")
    val brand: String,
    @param:JsonProperty("placement")
    @field:Size(max = 32, message = "length")
    val placement: String,
    @param:JsonProperty("kind")
    @field:Size(max = 16, message = "length")
    val kind: String,
)

/** Registering a brand. The slug is derived, never chosen — see [SponsorSlugGenerator]. */
data class SponsorCreateDto(
    @field:NotBlank
    @field:Size(min = 2, max = 80)
    val name: String,

    @field:Size(max = 160)
    val legalName: String? = null,

    @field:Size(max = 600)
    val about: String? = null,

    /** A [SponsorCategory] name. Unknown values are refused, not defaulted. */
    @field:NotBlank
    val category: String,

    @field:Size(max = 200)
    val website: String? = null,

    @field:Size(max = 120)
    val headquarters: String? = null,
)

/**
 * Editing a brand. Every field is optional; a null leaves the stored value
 * alone rather than clearing it, because a partial form must not wipe what it
 * did not show.
 */
data class SponsorUpdateDto(
    @field:Size(min = 2, max = 80)
    val name: String? = null,

    @field:Size(max = 160)
    val legalName: String? = null,

    @field:Size(max = 600)
    val about: String? = null,

    val category: String? = null,

    @field:Size(max = 200)
    val website: String? = null,

    @field:Size(max = 120)
    val headquarters: String? = null,

    /** `#rrggbb`. Anything else is refused — the client must not send a name. */
    @field:Pattern(regexp = "^#[0-9a-fA-F]{6}$", message = "must be a #rrggbb colour")
    val accent: String? = null,

    @field:Size(max = 40)
    val perkCode: String? = null,

    @field:Size(max = 300)
    val perkDescription: String? = null,

    val perkValidUntil: Long? = null,
)

/** Adding a teammate, by the nickname they are known by everywhere else. */
data class SponsorMemberAddDto(
    @field:NotBlank
    @field:Size(max = 64)
    val nickname: String,

    @field:NotBlank
    val role: String,
)

/** Promoting or demoting a teammate. */
data class SponsorMemberRoleDto(
    @field:NotBlank
    val role: String,
)

/** Why an application was turned down. Stored on the audit row, not shown publicly. */
data class SponsorRejectDto(
    @field:Size(max = 400)
    val reason: String? = null,
)

/**
 * A campaign as the brand sees it.
 *
 * The four money columns travel separately for the reason [SponsorCampaign]
 * gives: a brand reconciles against what it promised, what it has committed,
 * what reached a winner and what came back, and a single net figure answers
 * none of those.
 *
 * [remainingBudget] is derived rather than stored — it is the only figure the
 * client needs that the database does not have a column for, and computing it
 * here keeps the "may not commit more than promised" rule in one place.
 */
data class SponsorCampaignDto(
    @param:JsonProperty("id") val id: Long,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("prizeBoostBudget") val prizeBoostBudget: BigDecimal,
    /** Set aside for missions, on top of the prize boosts. */
    @param:JsonProperty("missionBudget") val missionBudget: BigDecimal = BigDecimal.ZERO,
    @param:JsonProperty("committedMissions") val committedMissions: BigDecimal = BigDecimal.ZERO,
    @param:JsonProperty("committedBoost") val committedBoost: BigDecimal,
    @param:JsonProperty("spentBoost") val spentBoost: BigDecimal,
    @param:JsonProperty("refundedBoost") val refundedBoost: BigDecimal,
    /** Budget minus what is already committed. Never negative. */
    @param:JsonProperty("remainingBudget") val remainingBudget: BigDecimal,
    /** The platform's fee on the budget, held while the campaign runs. */
    @param:JsonProperty("feeAmount") val feeAmount: BigDecimal,
    /** Whether the brand may still edit the name and the budget. */
    @param:JsonProperty("editable") val editable: Boolean,
    @param:JsonProperty("fundedAt") val fundedAt: Long? = null,
    @param:JsonProperty("settledAt") val settledAt: Long? = null,
    /** Empty on the list endpoint; filled on the detail one. */
    @param:JsonProperty("events") val events: List<SponsorCampaignEventDto> = emptyList(),
    /**
     * Why Launch is not available, by [SponsorCampaignBlocker] name. Empty
     * means it is. Detail endpoint only — the list would have to check a
     * balance per campaign to answer it.
     */
    @param:JsonProperty("launchBlockers") val launchBlockers: List<String> = emptyList(),
    /** The same, for Close. */
    @param:JsonProperty("closeBlockers") val closeBlockers: List<String> = emptyList(),
    /**
     * The events holding Close up, so the client can name them rather than
     * saying "some event".
     */
    @param:JsonProperty("blockingTournamentIds") val blockingTournamentIds: List<String> = emptyList(),
    /** The package the campaign was opened on (`event`, `series`, …), or null. */
    @param:JsonProperty("packageId") val packageId: String? = null,
    /** When the term ends, set at launch for a package with one. */
    @param:JsonProperty("endsAt") val endsAt: Long? = null,
    /** Live and inside its term: whether an event may still join the campaign. */
    @param:JsonProperty("takesEvents") val takesEvents: Boolean = false,
    /**
     * The five compliance gates, one row each in gate order (EG-605). Detail
     * endpoint only, like [launchBlockers], and for its reason: gate 5 reads
     * the billing member's balance.
     */
    @param:JsonProperty("checks") val checks: List<CampaignCheckDto> = emptyList(),
)

/**
 * How a campaign stands at one compliance gate: [gate] 1 to 5, [status]
 * `PASS`, `WARN` or `BLOCK`, and the [code] the client words it from.
 */
data class CampaignCheckDto(
    @param:JsonProperty("gate") val gate: Int,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("code") val code: String,
)

/** One tournament inside a campaign, and what the boost did there. */
data class SponsorCampaignEventDto(
    @param:JsonProperty("tournamentId") val tournamentId: String,
    @param:JsonProperty("boost") val boost: BigDecimal,
    @param:JsonProperty("paidAmount") val paidAmount: BigDecimal,
    @param:JsonProperty("refundedAmount") val refundedAmount: BigDecimal,
    /** True once the event settled — paid, refunded, or both. */
    @param:JsonProperty("settled") val settled: Boolean,
    /**
     * The tournament itself, so a campaign's events read as events rather than
     * as identifiers. Null when the row is gone — the money columns above are
     * still true and are still worth showing.
     */
    @param:JsonProperty("tournament") val tournament: SponsorTournamentRowDto? = null,
)

/**
 * Opening a campaign. The budget is a promise, not a payment: nothing is held
 * until the campaign is launched.
 */
data class SponsorCampaignCreateDto(
    @field:NotBlank
    @field:Size(min = 2, max = 120)
    val name: String,

    @field:DecimalMin("0.0")
    val prizeBoostBudget: BigDecimal = BigDecimal.ZERO,

    /** Set aside for missions, on top of the prize boosts. */
    @field:DecimalMin("0.0")
    val missionBudget: BigDecimal = BigDecimal.ZERO,

    /**
     * The self-serve package the campaign is bought on (`event`, `series`), or
     * null for none. Fixed here: [SponsorCampaignUpdateDto] does not carry it.
     */
    @field:Size(max = 32)
    val packageId: String? = null,
)

/** Editing a draft. Every field is replaced, never merged. */
data class SponsorCampaignUpdateDto(
    @field:NotBlank
    @field:Size(min = 2, max = 120)
    val name: String,

    @field:DecimalMin("0.0")
    val prizeBoostBudget: BigDecimal = BigDecimal.ZERO,

    @field:DecimalMin("0.0")
    val missionBudget: BigDecimal = BigDecimal.ZERO,
)

/**
 * One of the brand's upcoming events that no campaign holds yet, as the
 * campaign builder offers it (EG-605).
 */
data class SponsorAvailableEventDto(
    @param:JsonProperty("tournament") val tournament: SponsorTournamentRowDto,
    /**
     * Why this event cannot join the campaign the list was asked for, or null
     * when it can: `CAMPAIGN_CLOSED` on every row of a campaign that takes no
     * events, else `YOUTH_CATEGORY` before `YOUTH_MONEY_MISSION`, the order
     * gate 2 tells them in.
     */
    @param:JsonProperty("blockedReason") val blockedReason: String?,
)

/** The brand's own upcoming events to add to a campaign, all or none of them (EG-605). */
data class SponsorCampaignEventsAttachDto(
    @field:Size(min = 1, max = 50)
    val tournamentIds: List<String> = emptyList(),
)

/**
 * One mission a brand bought, as its own dashboard shows it.
 *
 * The claim counts are what board 5's "178/200 claims" bar is drawn from.
 */
data class SponsorMissionDto(
    @param:JsonProperty("id") val id: Long,
    @param:JsonProperty("template") val template: String,
    @param:JsonProperty("category") val category: String,
    @param:JsonProperty("integrity") val integrity: String,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("tournamentId") val tournamentId: String? = null,
    @param:JsonProperty("rewardType") val rewardType: String,
    @param:JsonProperty("rewardAmount") val rewardAmount: BigDecimal,
    @param:JsonProperty("threshold") val threshold: Int,
    @param:JsonProperty("capPerPlayer") val capPerPlayer: Int,
    @param:JsonProperty("capPerDay") val capPerDay: Int? = null,
    @param:JsonProperty("totalBudget") val totalBudget: BigDecimal,
    @param:JsonProperty("paid") val paid: BigDecimal,
    @param:JsonProperty("committed") val committed: BigDecimal,
    @param:JsonProperty("refunded") val refunded: BigDecimal,
    @param:JsonProperty("minReputation") val minReputation: Int,
    @param:JsonProperty("minAccountAgeDays") val minAccountAgeDays: Int,
    @param:JsonProperty("requiresJoinedEvent") val requiresJoinedEvent: Boolean,
    /** How many players have reached the bar, and how many have collected. */
    @param:JsonProperty("claimsReached") val claimsReached: Long,
    @param:JsonProperty("claimsPaid") val claimsPaid: Long,
    /**
     * Where a BRAND_QUIZ mission's quiz is in review (DRAFT, PENDING_REVIEW,
     * APPROVED, REJECTED); null for every other template, so the cabinet row
     * needs no call of its own.
     */
    @param:JsonProperty("quizStatus") val quizStatus: String? = null,
)

/**
 * What a brand may buy, and whether this deployment can actually measure it.
 *
 * [available] is false for a template whose signal nobody publishes yet. It is
 * on the wire rather than hidden because a brand deciding what to fund should
 * see the catalog, and must not be able to buy a mission that can never
 * complete.
 */
data class SponsorMissionTemplateDto(
    @param:JsonProperty("template") val template: String,
    @param:JsonProperty("category") val category: String,
    @param:JsonProperty("integrity") val integrity: String,
    @param:JsonProperty("verify") val verify: String,
    @param:JsonProperty("eventScoped") val eventScoped: Boolean,
    @param:JsonProperty("defaultThreshold") val defaultThreshold: Int,
    @param:JsonProperty("thresholdSettable") val thresholdSettable: Boolean,
    @param:JsonProperty("available") val available: Boolean,
    /**
     * Whether buying this one means pasting in a pool of the brand's own codes
     * rather than setting a money budget. The two are different purchases and
     * the form has to ask for different things.
     */
    @param:JsonProperty("paysCode") val paysCode: Boolean = false,
    /** Whether what the brand writes for it waits for a human before it runs. */
    @param:JsonProperty("needsReview") val needsReview: Boolean = false,
    /**
     * The server-side counter the template listens to (`MissionSignalKind`):
     * what is measured, which the brand cannot change. The showcase prints it
     * as code so a prospective sponsor reads the mechanism, not a promise.
     */
    @param:JsonProperty("trigger") val trigger: String,
    /** `CASH` from the mission budget, or `PROMO_CODE` from the brand's own pool. */
    @param:JsonProperty("reward") val reward: String,
    /**
     * How many times one player collects when the brand does not choose. The
     * cap is the brand's call on each mission it buys; this is where it starts.
     */
    @param:JsonProperty("capPerPlayer") val capPerPlayer: Int,
)

/** Buying a mission. The template fixes what is measured; this prices it. */
data class SponsorMissionCreateDto(
    @field:NotBlank
    val template: String,

    /** Null for a campaign-wide mission. */
    val tournamentId: String? = null,

    /**
     * Never negative; zero, or left out, for a code mission, whose pool is its
     * ceiling (EG-615). A money mission's floor of 0.01 depends on the
     * template, which a field constraint cannot see, so the service checks it.
     */
    @field:DecimalMin("0.0")
    val rewardAmount: BigDecimal = BigDecimal.ZERO,

    /** As [rewardAmount]: the service holds a money mission to 0.01 at least. */
    @field:DecimalMin("0.0")
    val totalBudget: BigDecimal = BigDecimal.ZERO,

    @field:Min(1)
    val threshold: Int = 1,

    @field:Min(1)
    val capPerPlayer: Int = DEFAULT_CAP_PER_PLAYER,

    val capPerDay: Int? = null,

    @field:Min(0)
    val minReputation: Int? = null,

    @field:Min(0)
    val minAccountAgeDays: Int? = null,

    val requiresJoinedEvent: Boolean = false,

    /**
     * The brand's own codes, for a mission that pays one.
     *
     * A pool rather than a generator: a code the platform invents means nothing
     * at the brand's till. The pool's size is the mission's ceiling — a code
     * mission is finite without a money budget behind it.
     */
    val promoCodes: List<String> = emptyList(),
) {
    companion object {
        /** Once per player. The public catalog shows the same figure, so the two cannot drift. */
        const val DEFAULT_CAP_PER_PLAYER = 1
    }
}

/** One player's standing on one mission, for their own card. */
data class MissionClaimDto(
    @param:JsonProperty("claimId") val claimId: Long,
    @param:JsonProperty("missionId") val missionId: Long,
    @param:JsonProperty("template") val template: String,
    @param:JsonProperty("category") val category: String,
    @param:JsonProperty("tournamentId") val tournamentId: String? = null,
    @param:JsonProperty("state") val state: String,
    @param:JsonProperty("progress") val progress: Int,
    @param:JsonProperty("threshold") val threshold: Int,
    @param:JsonProperty("rewardType") val rewardType: String,
    @param:JsonProperty("rewardAmount") val rewardAmount: BigDecimal,
    /** What is left in the mission's fund, for the card's escrow meter. */
    @param:JsonProperty("fundLeft") val fundLeft: BigDecimal,
    @param:JsonProperty("fundTotal") val fundTotal: BigDecimal,
    /** True when the mission ran out before this player could collect. */
    @param:JsonProperty("exhausted") val exhausted: Boolean,
    /** The code this player was handed, once they have collected it. */
    @param:JsonProperty("rewardCode") val rewardCode: String? = null,
    /** Whether collecting this one means answering a quiz first. */
    @param:JsonProperty("needsQuiz") val needsQuiz: Boolean = false,
    /** Whether collecting this one means agreeing to something first. */
    @param:JsonProperty("needsConsent") val needsConsent: Boolean = false,
    /**
     * Whether collecting this one moved something to the player: the reward
     * paid out of the campaign's escrow, or a code handed out (EG-597). False
     * while brand money is off, when a cash claim is marked paid with nothing
     * behind it, so the client says "+N to your balance" only when it is true.
     * Worked out at the claim and never stored: only the claim's own answer
     * and its PAID frame can say true; every other read says false.
     */
    @param:JsonProperty("credited") val credited: Boolean = false,
)

/** What a [MissionPushDto] says happened. */
enum class MissionPushKind {
    /** The player's claim moved towards the bar. */
    PROGRESS,

    /** The player reached the bar and the reward is promised to them. */
    CLAIMABLE,

    /** The player collected the reward. */
    PAID,

    /** The mission's fund moved under somebody else's claim, ran out, or ended. */
    FUND,
}

/**
 * One frame on a player's own `/topic/user/{id}/missions` (EG-597).
 *
 * Sent after the commit that made it true, best effort: a client that missed
 * one reads its claims again over REST. [claim] is the recipient's own claim
 * after the change for PROGRESS, CLAIMABLE and PAID, and null for FUND, which
 * goes to the other holders of an open claim on the mission and carries only
 * the fund. The fund is the mission's row as the change left it.
 */
data class MissionPushDto(
    @param:JsonProperty("kind") val kind: MissionPushKind,
    @param:JsonProperty("missionId") val missionId: Long,
    @param:JsonProperty("claim") val claim: MissionClaimDto? = null,
    /** The budget less what is paid and what is promised. */
    @param:JsonProperty("fundLeft") val fundLeft: BigDecimal,
    @param:JsonProperty("fundTotal") val fundTotal: BigDecimal,
    @param:JsonProperty("exhausted") val exhausted: Boolean,
    /** The mission ended with its campaign: the client drops its rows that were not paid. */
    @param:JsonProperty("ended") val ended: Boolean = false,
)

/** A brand's quiz as its own team sees it — answer key included. */
data class SponsorQuizDto(
    @param:JsonProperty("missionId") val missionId: Long,
    @param:JsonProperty("title") val title: String,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("passScore") val passScore: Int,
    @param:JsonProperty("editable") val editable: Boolean,
    @param:JsonProperty("reviewNote") val reviewNote: String? = null,
    @param:JsonProperty("questions") val questions: List<SponsorQuizQuestionDto> = emptyList(),
    /** How many codes are left in the pool, and how many were pasted in. */
    @param:JsonProperty("codesLeft") val codesLeft: Long = 0,
    @param:JsonProperty("codesTotal") val codesTotal: Long = 0,
    /**
     * Whose quiz this is. Filled on the admin queue only, where a reader meets
     * quizzes of many brands; the author's own view leaves both null.
     */
    @param:JsonProperty("brandSlug") val brandSlug: String? = null,
    @param:JsonProperty("brandName") val brandName: String? = null,
)

/**
 * One brand waiting for a person to read its application (EG-608).
 *
 * Same words as [BrandDto] for the category, so the admin page prints what the
 * brand's own page prints. [submittedAt] is the latest time the brand put its
 * application in -- there is no column for it; it is read off the audit trail.
 */
data class SponsorPendingBrandDto(
    @param:JsonProperty("slug") val slug: String,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("logoUrl") val logoUrl: String?,
    @param:JsonProperty("accent") val accent: String?,
    @param:JsonProperty("website") val website: String?,
    @param:JsonProperty("category") val category: String,
    @param:JsonProperty("categoryLabel") val categoryLabel: String,
    @param:JsonProperty("categoryPolicy") val categoryPolicy: String,
    @param:JsonProperty("submittedAt") val submittedAt: Long?,
    @param:JsonProperty("members") val members: Int,
)

data class SponsorQuizQuestionDto(
    @param:JsonProperty("prompt") val prompt: String,
    @param:JsonProperty("options") val options: List<String>,
    /**
     * Null on everything a player receives. The answer key never leaves the
     * server, or the mission is one anybody can pass with the network tab open.
     */
    @param:JsonProperty("correctIndex") val correctIndex: Int? = null,
)

/** Writing the quiz. Replaces the questions wholesale, never merges them. */
data class SponsorQuizSaveDto(
    @field:NotBlank
    @field:Size(min = 2, max = 200)
    val title: String,

    @field:Size(min = 1, max = 10)
    val questions: List<SponsorQuizQuestionSaveDto> = emptyList(),

    @field:Min(1)
    val passScore: Int = 1,
)

data class SponsorQuizQuestionSaveDto(
    @field:NotBlank
    @field:Size(min = 2, max = 300)
    val prompt: String,

    @field:Size(min = 2, max = 6)
    val options: List<String> = emptyList(),

    @field:Min(0)
    val correctIndex: Int = 0,
)

/** A reviewer's refusal, with the sentence the brand will read. */
data class SponsorQuizRejectDto(
    @field:Size(max = 400)
    val note: String? = null,
)

/** The quiz as a player is served it. */
data class QuizAttemptDto(
    @param:JsonProperty("missionId") val missionId: Long,
    @param:JsonProperty("title") val title: String,
    @param:JsonProperty("passScore") val passScore: Int,
    @param:JsonProperty("questions") val questions: List<SponsorQuizQuestionDto>,
)

/** What a player sent back. Graded here, never on their machine. */
data class QuizAnswersDto(
    val answers: List<Int> = emptyList(),
)

/** How it went, and nothing about which ones were wrong. */
data class QuizResultDto(
    @param:JsonProperty("passed") val passed: Boolean,
    @param:JsonProperty("correct") val correct: Int,
    @param:JsonProperty("passScore") val passScore: Int,
)

/**
 * A consent a player has given, as they see it in their own list.
 *
 * [text] is the wording they actually agreed to, not the brand's current one.
 *
 * [nickname] is filled only on the brand's own list, where it is the point:
 * a brand that may name a winner has to know whom it may name (EG-604). The
 * player's list leaves it out, since it would only be their own. [campaignId]
 * is the campaign the latest grant came through; one row per brand and
 * purpose, so a re-grant through another campaign moves it.
 */
data class SponsorConsentDto(
    @param:JsonProperty("id") val id: Long,
    @param:JsonProperty("sponsorSlug") val sponsorSlug: String? = null,
    @param:JsonProperty("sponsorName") val sponsorName: String? = null,
    @param:JsonProperty("purpose") val purpose: String,
    @param:JsonProperty("shares") val shares: String,
    @param:JsonProperty("text") val text: String,
    @param:JsonProperty("textVersion") val textVersion: String,
    @param:JsonProperty("grantedAt") val grantedAt: Long,
    @param:JsonProperty("withdrawnAt") val withdrawnAt: Long? = null,
    @param:JsonProperty("nickname") val nickname: String? = null,
    @param:JsonProperty("campaignId") val campaignId: Long? = null,
)

/**
 * One thing a prize winner of a sponsored event may let its brand do with
 * their name (EG-604), offered on the event's page once it has settled.
 *
 * [consentId] and [grantedAt] are set while the player's consent for this
 * purpose stands. It is per brand, so one given after another of the brand's
 * events already shows here as given.
 */
data class MediaConsentOfferDto(
    @param:JsonProperty("campaignId") val campaignId: Long,
    @param:JsonProperty("sponsorSlug") val sponsorSlug: String,
    @param:JsonProperty("sponsorName") val sponsorName: String,
    @param:JsonProperty("tournamentId") val tournamentId: String,
    @param:JsonProperty("place") val place: Int,
    @param:JsonProperty("purpose") val purpose: String,
    @param:JsonProperty("shares") val shares: String,
    @param:JsonProperty("text") val text: String,
    @param:JsonProperty("textVersion") val textVersion: String,
    @param:JsonProperty("granted") val granted: Boolean,
    @param:JsonProperty("consentId") val consentId: Long? = null,
    @param:JsonProperty("grantedAt") val grantedAt: Long? = null,
)

/**
 * A prize winner agreeing to be named by the brand behind [campaignId]. The
 * purpose is checked by the service, so that anything but the two media ones
 * is a 400 with a sentence rather than a parse failure.
 */
data class MediaConsentGrantDto(
    @field:Positive
    val campaignId: Long,

    @field:NotBlank
    val purpose: String,
)

/** The wording a player is being asked to agree to, before they do. */
data class ConsentOfferDto(
    @param:JsonProperty("missionId") val missionId: Long,
    @param:JsonProperty("sponsorName") val sponsorName: String,
    @param:JsonProperty("purpose") val purpose: String,
    @param:JsonProperty("shares") val shares: String,
    @param:JsonProperty("text") val text: String,
    @param:JsonProperty("textVersion") val textVersion: String,
    @param:JsonProperty("granted") val granted: Boolean,
)

/**
 * What a tournament's sponsored missions have paid, for the block on its page.
 *
 * Public, in the same category as `GET /tournaments/{id}/reach`: these are
 * counts anyone who played the event could tally, and none of them names a
 * person. [players] is a headcount, not a roster.
 *
 * Scoped to the missions attached to this tournament. A campaign-wide mission
 * carries no tournament of its own, so it is outside these numbers by
 * construction — the panel's copy says as much rather than implying a total.
 */
data class MissionPayoutSummaryDto(
    val claimedToday: Long,
    val paidToday: java.math.BigDecimal,
    val paidTotal: java.math.BigDecimal,
    val players: Long,
    /** Every mission on this event has ended, so nothing more can be claimed. */
    val closed: Boolean,
)

/**
 * One movement of a brand's money, as its statement lists it (EG-610).
 *
 * [amount] is the signed change to the payer's available balance (− out,
 * + back), so the rows sum to what that balance moved. [kind] names the
 * ledger row in the brand's words; a client that meets one it does not know
 * renders it as "Other". [campaignId]/[campaignName] name the campaign the
 * money belongs to — on an event's row, the campaign the event is attached
 * to, if any. A mission payout names its campaign, not the mission: the
 * ledger references the campaign only. [mixed] marks an event where the payer
 * also put their own money (the organizer's fund or an entry), whose release
 * and charge the ledger cannot split from the boost.
 */
data class SponsorStatementRowDto(
    @param:JsonProperty("id") val id: Long,
    @param:JsonProperty("at") val at: Long,
    @param:JsonProperty("kind") val kind: String,
    @param:JsonProperty("amount") val amount: BigDecimal,
    @param:JsonProperty("campaignId") val campaignId: Long?,
    @param:JsonProperty("campaignName") val campaignName: String?,
    @param:JsonProperty("tournamentId") val tournamentId: String?,
    @param:JsonProperty("tournamentName") val tournamentName: String?,
    @param:JsonProperty("payer") val payer: String,
    @param:JsonProperty("mixed") val mixed: Boolean,
)

/**
 * One page of the statement, newest first; [hasMore] says whether `Load more`
 * has anything to load.
 *
 * There is no page number. [nextCursor] is an opaque token naming the last row
 * of this page: hand it back as `after` to get the next one, so that a
 * movement written while somebody is reading cannot shift the window under
 * them (EG-633). It is null when there is nothing more to ask for.
 *
 * The server issues it rather than letting the client build one out of a row,
 * because a row's [SponsorStatementRowDto.at] is milliseconds and the ledger
 * keeps microseconds — a cursor rounded to the row's own `at` would land just
 * before it and show it twice.
 */
data class SponsorStatementPageDto(
    @param:JsonProperty("items") val items: List<SponsorStatementRowDto>,
    @param:JsonProperty("size") val size: Int,
    @param:JsonProperty("hasMore") val hasMore: Boolean,
    @param:JsonProperty("nextCursor") val nextCursor: String?,
)
