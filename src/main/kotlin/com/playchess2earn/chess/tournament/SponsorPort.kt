package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import java.math.BigDecimal
import java.time.Instant

/**
 * Everything `tournament` needs to know about a brand in order to charge it.
 *
 * Declared **here, in the consumer**, with the adapter in `sponsor` — which
 * already depends on `tournament` for the event rows its public page renders.
 * The edge therefore points one way only and no module cycle forms. Same
 * doctrine as [TrophyPort] and [ReferralPort] over in `game`.
 *
 * The surface is one method on purpose. The traffic in the other direction —
 * a brand page listing its events, with pools, entrants and winners — is a fat
 * read, and a port for that would mean re-declaring most of `TournamentCardDto`
 * inside `sponsor`. That direction stays a direct call.
 */
interface SponsorPort {
    /**
     * The brand [actorUserId] may commit money for, or why not.
     *
     * A [SponsorFundingResult.Refused] means refuse the sponsorship outright,
     * not carry on without it: a request naming a brand it cannot use is a
     * mistake, not a hint to proceed without one. The reason rides along so
     * the organizer is told which thing to fix — see [SponsorFundingRefusal]
     * for what each covers and what it deliberately does not say.
     *
     * [youth] is the request's own "Youth event" flag (EG-602): a youth event
     * takes only a brand carried for all ages, and no campaign that pays money
     * missions.
     *
     * [eventStartsAt] is when the event being created begins. A campaign with
     * a term takes no event that starts after it ends, however many days are
     * left on the term itself: the campaign waits for every event it holds, so
     * one starting next spring would keep it, its missions and the money it
     * holds open until then, and the thirty days the brand bought would stop
     * being thirty days (EG-627).
     */
    fun resolveFunding(
        sponsorId: Long,
        campaignId: Long?,
        actorUserId: Long,
        youth: Boolean,
        eventStartsAt: Instant,
    ): SponsorFundingResult

    /**
     * Books [tournamentId] against a campaign and raises what it has committed
     * by [boost] — zero when brand money is off or the organizer gave none,
     * and the event joins the campaign all the same (EG-605).
     *
     * Called inside the transaction that creates the tournament, and false
     * means refuse the whole request. Synchronous rather than an event on
     * purpose: the campaign's committed total has to move with the escrow it
     * accounts for, and an event would leave the database's
     * "committed <= budget" check guarding a number that had not caught up.
     */
    fun attachToCampaign(campaignId: Long, tournamentId: String, boost: BigDecimal): Boolean
}

/**
 * The brand's own words, for the card beside the arena chat.
 *
 * A port of its own, not a method on [SponsorPort]: that one is implemented
 * by an adapter that needs the campaign service, which reaches back into
 * `TournamentQueryService` — the very reader that wants the blurb. A read this
 * small gets an adapter that depends on the brand repository and nothing else,
 * so the context has no cycle to refuse.
 *
 * Read at request time rather than snapshotted with the kit: the name, logo
 * and accent are the mark an event ran under and must not repaint, but a
 * blurb is prose, and a brand that rewrites its story should be read as it is
 * today. Null when the brand wrote none, or is gone.
 */
interface SponsorBlurbPort {
    fun aboutOf(sponsorId: Long): String?
}

/**
 * What [SponsorPort.resolveFunding] answers: the brand's terms, or a reason.
 *
 * Sealed rather than nullable so a caller cannot forget that a refusal has a
 * reason — `when` over it is exhaustive, and the reason is what becomes the
 * error code the organizer's screen branches on.
 */
sealed interface SponsorFundingResult {
    data class Funded(val funding: SponsorFunding) : SponsorFundingResult

    data class Refused(val reason: SponsorFundingRefusal) : SponsorFundingResult
}

/**
 * Why a brand could not be resolved for a request.
 *
 * Fewer values than checks, on purpose. Everything about the brand's own
 * state and the caller's standing with it is one reason: telling a caller
 * "that brand exists but is unverified" or "you are a member, just the wrong
 * kind" is an oracle over data the brand has not published. The others are
 * kept apart because their remedies live on different screens, and are only
 * ever told to somebody [NOT_ALLOWED] has already let through.
 */
enum class SponsorFundingRefusal {
    /**
     * No such brand, the caller is not a member, their role cannot spend, the
     * brand is not verified, or its category is one we do not carry.
     */
    NOT_ALLOWED,

    /** The caller may spend for the brand, but nobody on it is set to be billed. */
    NO_BILLING_MEMBER,

    /** The campaign named is not this brand's, or is not running. */
    CAMPAIGN_NOT_LIVE,

    /** A youth event, and the brand's category is not carried for all ages (EG-602). */
    YOUTH_CATEGORY,

    /** A youth event booked against a campaign that pays a money mission (EG-602). */
    YOUTH_MONEY_MISSION,

    /**
     * The campaign is running, and the event starts after its term ends
     * (EG-627). Apart from [CAMPAIGN_NOT_LIVE] because the campaign is live
     * and the remedy is the event's own date, not another campaign.
     */
    EVENT_AFTER_CAMPAIGN_TERM,
}

/**
 * A brand's terms at the moment a tournament is created.
 *
 * Everything here is snapshotted onto the tournament row rather than joined at
 * read time. A brand that rebrands next year must not silently repaint the
 * header of an event that ran under the old mark — and at settlement, months
 * later, the money must go against the person who was actually charged, not
 * whoever holds billing by then.
 */
data class SponsorFunding(
    val sponsorId: Long,
    val slug: String,
    val name: String,
    val logoUrl: String?,
    val accent: String?,
    /** Whose balance carries the brand's escrow. A real, named person. */
    val funder: User,
    val maxBoostUsd: BigDecimal,
    val minBoostUsd: BigDecimal,
    /** The campaign this event is being booked against, when there is one. */
    val campaignId: Long? = null,
    /**
     * What is left of that campaign's budget. Null with no campaign; the event
     * ceiling is the lower of this and [maxBoostUsd], because a campaign that
     * has committed all of its budget cannot fund one more event however small.
     */
    val remainingCampaignBudget: BigDecimal? = null,
    /**
     * `sponsor.enforce && money.enforce`, computed inside `sponsor` so
     * `tournament` never reads `SponsorProperties` — which would be a real
     * import edge for the sake of one boolean.
     */
    val moneyAllowed: Boolean,
)
