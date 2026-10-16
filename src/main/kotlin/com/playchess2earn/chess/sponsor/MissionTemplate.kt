package com.playchess2earn.chess.sponsor

import java.time.Instant

/**
 * What a sponsor can actually buy — the whole catalog, as a closed enum.
 *
 * ### Why an enum and not a row
 *
 * The design's board 3 lists three missions that must never exist: "win a game
 * with the Scandinavian Defence", "win two games in a row", "finish in the top
 * ten". Each pays for something that happens *on the board*, which turns a
 * sponsor's budget into pressure on rated play. A table of sponsor-authored
 * missions would make those expressible and leave a UI check as the only thing
 * standing between a brand and buying one. A closed enum makes them
 * unexpressible: there is no value to select, and adding one is a code review
 * with this comment attached.
 *
 * The second half of that guarantee is [MissionSignal], the only input a
 * mission's progress is ever computed from. It carries counters and nothing
 * else — no place, no score, no result, no opening. Adding such a field to it
 * is the change review must refuse, because it is the change that would make a
 * play-altering mission possible again.
 *
 * ### Rewards are not part of the template
 *
 * A brand chooses the amount and the caps; the template fixes what is measured
 * and how it is verified. That split is what keeps [integrity] honest — a
 * sponsor can make a mission more generous, never less fair.
 */
enum class MissionTemplate(
    val category: MissionCategory,
    val integrity: MissionIntegrity,
    val verify: MissionVerification,
    /** Whether the mission belongs to one tournament rather than the campaign. */
    val isEventScoped: Boolean,
    val defaultThreshold: Int,
    /** Whether the sponsor may move the bar. */
    val isThresholdSettable: Boolean,
) {
    /**
     * Entered the event and reached the end of it.
     *
     * Pays the same to the winner and to whoever came last — it measures
     * turning up, which is the only thing about a tournament a sponsor may pay
     * for.
     */
    FINISH_EVENT(
        category = MissionCategory.PRESENCE,
        integrity = MissionIntegrity.NON_PLAY,
        verify = MissionVerification.SERVER_EVENT,
        isEventScoped = true,
        defaultThreshold = 1,
        isThresholdSettable = false,
    ),

    /**
     * Played at least N games in the event.
     *
     * The design says "play every round". This is a **time-boxed arena**, not a
     * Swiss: pairings are fed on a clock until the end time, so how many games
     * a player gets depends on how quickly their boards finish. "Every round"
     * is not a quantity that exists here, and a mission promising it would be
     * unmeetable for a player whose games ran long. A count the sponsor picks
     * measures the same intent and can actually be reached.
     */
    PLAY_GAMES(
        category = MissionCategory.PRESENCE,
        integrity = MissionIntegrity.NON_PLAY,
        verify = MissionVerification.SERVER_EVENT,
        isEventScoped = true,
        defaultThreshold = 3,
        isThresholdSettable = true,
    ),

    /**
     * Solved a free puzzle today.
     *
     * Off-board by construction: puzzles are not rated play, so paying for one
     * cannot move a rating or a result. Not "the branded puzzle of the day" —
     * there is no puzzle of the day to brand. Every player is served an unseen
     * puzzle in their own rating band, so no single shared object exists.
     */
    SOLVE_PUZZLE(
        category = MissionCategory.SKILL,
        integrity = MissionIntegrity.OFF_BOARD,
        verify = MissionVerification.SERVER_EVENT,
        isEventScoped = false,
        defaultThreshold = 1,
        isThresholdSettable = false,
    ),

    /**
     * Reached an N-day puzzle streak.
     *
     * The streak the platform keeps is **calendar-day** and platform-wide, not
     * "three during this event" — so the copy has to say days. Measuring what
     * we actually store beats promising what we do not.
     */
    PUZZLE_STREAK(
        category = MissionCategory.SKILL,
        integrity = MissionIntegrity.OFF_BOARD,
        verify = MissionVerification.SERVER_EVENT,
        isEventScoped = false,
        defaultThreshold = 3,
        isThresholdSettable = true,
    ),

    /**
     * Brought somebody who went on to play a staked game.
     *
     * The platform's own referral activation, reused rather than redefined: it
     * already waits for the invitee to do something costly, which is a better
     * anti-fraud gate than "their last round" and is already idempotent per
     * invitee. Pays the referrer, on top of the platform's own bonus.
     */
    BRING_A_FRIEND(
        category = MissionCategory.ADVOCACY,
        integrity = MissionIntegrity.NON_PLAY,
        verify = MissionVerification.REFERRAL_CHAIN,
        isEventScoped = false,
        defaultThreshold = 1,
        isThresholdSettable = false,
    ),

    /**
     * Watched the event's live boards for N minutes.
     *
     * Counted by sampling — a tick credits everybody who is present when it
     * fires — because the platform has no reliable "stopped watching" signal:
     * a node that dies without a DISCONNECT leaves a viewer on the books until
     * a TTL expires. Sampling over-credits by at most one tick; measuring
     * `leave − join` would over-credit by hours.
     *
     * Be honest in the copy about what this pays for: having the boards open.
     * The per-day cap and the eligibility floor are what keep that from being
     * a wage for leaving a tab in the background.
     */
    WATCH_MINUTES(
        category = MissionCategory.AUDIENCE,
        integrity = MissionIntegrity.NON_PLAY,
        verify = MissionVerification.SERVER_EVENT,
        isEventScoped = true,
        defaultThreshold = 10,
        isThresholdSettable = true,
    ),

    /**
     * Answered the brand's own questions correctly.
     *
     * The only mission whose content a sponsor writes, which is why the quiz
     * behind it carries a review state and why a campaign will not launch with
     * one that has not been read. Off-board by construction — it is a form,
     * not a game — and it pays a promo code from the brand's own pool rather
     * than cash.
     */
    BRAND_QUIZ(
        category = MissionCategory.BRAND,
        integrity = MissionIntegrity.OFF_BOARD,
        verify = MissionVerification.SERVER_EVENT,
        isEventScoped = false,
        defaultThreshold = 1,
        isThresholdSettable = false,
    ),

    /**
     * Agreed to hear from the brand.
     *
     * The only mission that moves personal data, and the only one paid for an
     * agreement rather than an action. It is gated by
     * `SponsorProperties.consentMissionsEnabled`, off by default, because
     * whether consent paid for is freely given is a question this code cannot
     * answer — see [SponsorConsent].
     */
    NEWSLETTER_OPT_IN(
        category = MissionCategory.BRAND,
        integrity = MissionIntegrity.OFF_BOARD,
        verify = MissionVerification.CONSENT_RECORD,
        isEventScoped = false,
        defaultThreshold = 1,
        isThresholdSettable = false,
    ),
    ;

    /** Where the counter that drives this mission comes from. */
    val source: MissionSignalKind
        get() = when (this) {
            FINISH_EVENT, PLAY_GAMES -> MissionSignalKind.TOURNAMENT_FINISHED
            SOLVE_PUZZLE -> MissionSignalKind.PUZZLE_SOLVED
            PUZZLE_STREAK -> MissionSignalKind.PUZZLE_STREAK
            BRING_A_FRIEND -> MissionSignalKind.REFERRAL_ACTIVATED
            WATCH_MINUTES -> MissionSignalKind.SPECTATE_MINUTES
            BRAND_QUIZ -> MissionSignalKind.QUIZ_PASSED
            NEWSLETTER_OPT_IN -> MissionSignalKind.CONSENT_GRANTED
        }

    /**
     * What this template reads off a signal.
     *
     * Two templates share the tournament signal and read it differently:
     * finishing is a yes-or-no, so the bar is one and the count is irrelevant;
     * playing N games is the count itself. Folding both into "whatever the
     * signal carries" would make a finisher's card read "5 / 1".
     *
     * Every arm returns an **absolute** value — see [MissionSignal].
     */
    fun progressFrom(signal: MissionSignal): Int = when (this) {
        // Reaching the end is worth one, whatever the scoreboard says. So is
        // passing a quiz or agreeing to something: they happen or they do not.
        FINISH_EVENT, SOLVE_PUZZLE, BRAND_QUIZ, NEWSLETTER_OPT_IN -> 1
        PLAY_GAMES, PUZZLE_STREAK, BRING_A_FRIEND, WATCH_MINUTES -> signal.value
    }

    /** Whether this template's content has to be read before it can serve. */
    val needsReview: Boolean get() = this == BRAND_QUIZ

    /** Whether the reward comes out of a code pool rather than a money budget. */
    val paysCode: Boolean get() = this == BRAND_QUIZ

    /**
     * What a player collects: the brand's own code, or money from the mission
     * budget. Fixed by the template, so a mission carries it from the day it
     * is bought and the catalog can say so before anyone buys one.
     */
    val rewardType: MissionRewardType get() = if (paysCode) MissionRewardType.PROMO_CODE else MissionRewardType.CASH
}

/** The five groups the design's catalog is drawn in. */
enum class MissionCategory { PRESENCE, AUDIENCE, SKILL, BRAND, ADVOCACY }

/**
 * How far a mission is allowed to sit from the game.
 *
 * There is deliberately no third value. A rated event accepts only these two,
 * and the check exists so that the day somebody adds a third class it fails
 * closed rather than silently becoming legal everywhere.
 */
enum class MissionIntegrity {
    /** Touches the platform but never the board: turning up, finishing. */
    NON_PLAY,

    /** Happens away from rated play entirely: puzzles, quizzes. */
    OFF_BOARD,
}

/** Which kind of evidence settles a claim. Never the player's own word. */
enum class MissionVerification { SERVER_EVENT, CONSENT_RECORD, REFERRAL_CHAIN }

/** Which server-side counter a template listens to. */
enum class MissionSignalKind {
    TOURNAMENT_FINISHED,
    PUZZLE_SOLVED,
    PUZZLE_STREAK,
    REFERRAL_ACTIVATED,
    SPECTATE_MINUTES,
    QUIZ_PASSED,
    CONSENT_GRANTED,
}

/**
 * One observation about a player, and everything a mission may know about them.
 *
 * **This type is the fair-play guarantee.** Progress is only ever computed from
 * one of these, and it carries counters: how many games were played, whether
 * the event was seen through, how long a puzzle streak runs. There is no place,
 * no score, no result, no colour, no opening and no rating — so a mission that
 * paid for any of those could not be written even if a template for it existed.
 *
 * Adding a result-shaped field here is the change that reopens that door.
 *
 * [value] is **absolute, never a delta**. Every listener writes progress as
 * `max(progress, value)` because the events that carry these re-publish, and a
 * counter incremented per delivery would pay twice for one afternoon.
 */
data class MissionSignal(
    val kind: MissionSignalKind,
    val userId: Long,
    /** The event this observation belongs to, for event-scoped templates. */
    val tournamentId: String? = null,
    val value: Int,
    /**
     * When the thing observed happened. It decides a per-day mission's period.
     *
     * Not when the signal arrived: an event can be delivered again after UTC
     * midnight, and keyed by that delivery one afternoon's play would open,
     * and pay, a second day's claim.
     */
    val occurredAt: Instant,
)
