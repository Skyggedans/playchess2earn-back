package com.playchess2earn.chess.shared.exception

/**
 * Machine-readable reason for a refusal, carried alongside the HTTP status in
 * [ApiExceptionDto.error].
 *
 * The status alone is not enough for the client: a sign-in can fail with 403
 * because the e-mail is unconfirmed or because the account was closed, and
 * those are different screens. Clients switch on THIS, never on [ApiExceptionDto.message]
 * — the message is human copy and is free to change.
 */
enum class ApiErrorCode {
    /** Sign-up: the e-mail already belongs to an account. */
    EMAIL_TAKEN,

    /** Sign-up: the nickname already belongs to an account. */
    NICKNAME_TAKEN,

    /** Sign-in: credentials were correct, but the e-mail was never confirmed. */
    EMAIL_NOT_CONFIRMED,

    /** Sign-in: the account was closed (soft-deleted). */
    ACCOUNT_DISABLED,

    /** The submitted password does not meet the strength policy. */
    WEAK_PASSWORD,

    /** A confirmation or reset token exists but is past its lifetime. */
    TOKEN_EXPIRED,

    /** A confirmation or reset token is unknown, already used, or of the wrong kind. */
    TOKEN_INVALID,

    /** Real-money play is not offered in the caller's region at all. */
    GEO_BLOCKED,

    /** The caller's region may play, but never for money. */
    GEO_FREE_PLAY_ONLY,

    /** A deposit would pass a deposit cap the player set for themselves. */
    RG_DEPOSIT_LIMIT,

    /** A stake is over the per-game cap the player set for themselves. */
    RG_STAKE_LIMIT,

    /** The player is down to the loss limit they set for themselves. */
    RG_LOSS_LIMIT,

    /** The player is inside a timeout they started. Ends on its own. */
    RG_TIMEOUT_ACTIVE,

    /** The player is self-excluded. Does not end on its own. */
    RG_SELF_EXCLUDED,

    /**
     * An appeal could not be opened because too few reviewers are independent of
     * the original panel right now. Transient: the client should say "try again
     * later" rather than "you cannot appeal", and nothing has been spent.
     */
    APPEAL_NO_REVIEWERS,

    /**
     * A stake is over the cap the player's reputation band imposes.
     *
     * Distinct from [RG_STAKE_LIMIT], which is a limit the player chose. They
     * share a status, so the client needs the code to tell "you set this" from
     * "the platform set this" — and the two panels say very different things.
     */
    REPUTATION_STAKE_CAP,

    /**
     * A restricted account must confirm its e-mail again before it may stake.
     *
     * Named for what it actually is. The profile used to promise "re-verification
     * required", which nothing in this product can deliver — KYC here is a person
     * reading photos, not an identity provider, and there is no TOTP — so the mechanism became a fresh confirmation
     * on the address of record, and the copy was changed to match rather than the
     * other way round.
     */
    REPUTATION_REVERIFY_EMAIL,

    /**
     * The moderator calibration test cannot be sat right now: there are not
     * enough resolved, unanimous cases to draw a paper from.
     *
     * Transient and nothing is spent, exactly like [APPEAL_NO_REVIEWERS] — the
     * client says "try again later", never "you cannot moderate".
     */
    CALIBRATION_NO_CASES,

    /** A calibration attempt is inside its cooldown. Says when it lifts. */
    CALIBRATION_COOLDOWN,

    /** Becoming a moderator was refused because the calibration is not passed. */
    CALIBRATION_REQUIRED,

    /** Becoming a moderator was refused because the bond is not posted. */
    BOND_REQUIRED,

    /** The bond could not be posted because the balance does not cover it. */
    BOND_INSUFFICIENT_FUNDS,

    /**
     * The recipient does not accept messages from the sender.
     *
     * One code for every reason — policy, or messaging yourself — because the
     * screen says the same thing either way and enumerating them would tell a
     * stranger which setting somebody has.
     */
    DM_NOT_ALLOWED,

    /** A withdrawal arrived without the code that authorises it. */
    WITHDRAWAL_CODE_REQUIRED,

    /**
     * The code does not open this withdrawal.
     *
     * Wrong, unknown, already spent, or issued for a different destination — one
     * code for all four. Telling a caller "right code, wrong address" is an
     * oracle, and the remedy is the same either way.
     */
    WITHDRAWAL_CODE_INVALID,

    /**
     * The code was right once and is not any more.
     *
     * Apart from [WITHDRAWAL_CODE_INVALID] because the ways out differ: an
     * expired code has a one-click remedy and a bogus one does not.
     */
    WITHDRAWAL_CODE_EXPIRED,

    /** Another code was asked for too soon, or too many times this hour. */
    WITHDRAWAL_CODE_THROTTLED,

    /**
     * A withdrawal needs an approved identity check and this account has never
     * sent one for review (none at all, or one still being drafted).
     *
     * Carried on a 403 with [KYC_IN_REVIEW] and [KYC_REJECTED], one per status,
     * because each is a different screen: the client turns its withdrawal form
     * into "verify your identity" on THIS, never on the message (EG-843).
     */
    KYC_REQUIRED,

    /** A withdrawal needs an approved identity check, and this account's is being reviewed. */
    KYC_IN_REVIEW,

    /** A withdrawal needs an approved identity check, and this account's was not accepted. */
    KYC_REJECTED,

    /**
     * The owner asked to call a withdrawal back once it was too late: approved,
     * sent once, settled, or filed by a standing instruction rather than by hand.
     *
     * Carried on a 409. The client branches on THIS to reload the withdrawal and
     * show where it got to, rather than offering the cancel again.
     */
    WITHDRAWAL_NOT_CANCELLABLE,

    /**
     * The whole platform is down for scheduled work.
     *
     * Carried on a 503, and the client must branch on THIS rather than on the
     * status: [APPEAL_NO_REVIEWERS] is also a 503 and means something entirely
     * different, so a client that walled itself off on any 503 would break
     * appeals.
     */
    MAINTENANCE,

    /**
     * The request named a brand this caller may not spend for.
     *
     * One code for every reason — no such brand, not a member, a role that
     * cannot spend, a brand that is not verified or whose category we do not
     * carry. Enumerating them would tell a stranger which brands exist and in
     * what state, and the client's remedy is the same either way: pick a brand
     * you act for. Carried on a 403.
     */
    SPONSOR_NOT_ALLOWED,

    /**
     * The caller may spend for the brand, but nobody on it is set to be billed.
     *
     * Apart from [SPONSOR_NOT_ALLOWED] because the fix is on a different
     * screen — the brand's members page, not the picker — and the person who
     * hit it is exactly the person who can go there.
     */
    SPONSOR_NO_BILLING_MEMBER,

    /**
     * The campaign named is not this brand's, or is not running.
     *
     * The client sends a campaign it believes is live; this says its list is
     * stale, and it should reload the brand's campaigns rather than retry.
     */
    SPONSOR_CAMPAIGN_NOT_LIVE,

    /** The brand's contribution is under the per-event floor. The message says the floor. */
    SPONSOR_BOOST_BELOW_MIN,

    /**
     * The brand's contribution is over the per-event cap.
     *
     * Distinct from [SPONSOR_CAMPAIGN_BUDGET_EXCEEDED]: this is a fixed rule
     * the client can re-check locally, that one is a moving number.
     */
    SPONSOR_BOOST_ABOVE_MAX,

    /**
     * The campaign has less left to commit than the contribution asked for.
     *
     * The message carries the remainder so the client can pre-fill it; the
     * client branches on THIS so it knows to offer that rather than "lower the
     * number" in the abstract.
     */
    SPONSOR_CAMPAIGN_BUDGET_EXCEEDED,

    /**
     * The brand's billing member cannot cover the contribution.
     *
     * Not the organizer's balance — the client must not send them to top up.
     * The message names the brand for the same reason.
     */
    SPONSOR_INSUFFICIENT_FUNDS,

    /**
     * The organizer cannot cover the prize fund they are guaranteeing.
     *
     * The twin of [SPONSOR_INSUFFICIENT_FUNDS] on the other balance, and the
     * one refusal here whose remedy IS a deposit — so the client shows the
     * top-up path on this and only this.
     */
    TOURNAMENT_INSUFFICIENT_FUNDS,

    /**
     * The organizer has created as many tournaments today as anybody may.
     *
     * Carried on a 429. Nothing in the request is wrong, so the client says
     * "tomorrow" rather than re-opening the form for edits.
     */
    TOURNAMENT_DAILY_QUOTA,

    /**
     * The campaign refused the event between the ceiling check and the write.
     *
     * Carried on a 409 and nothing was created or held. Transient in the way
     * [APPEAL_NO_REVIEWERS] is: the client offers "try again", and reloads the
     * campaign before it does.
     */
    SPONSOR_CAMPAIGN_CHANGED,

    /**
     * A youth event, and the brand's category is not carried for all ages
     * (EG-602).
     *
     * Told only to somebody who may spend for the brand, after every check
     * [SPONSOR_NOT_ALLOWED] covers, so it says nothing to a stranger. Carried
     * on a 403: the request is not theirs to make as it stands, and the remedy
     * is a different brand or an event that is not for juniors.
     */
    SPONSOR_YOUTH_CATEGORY,

    /**
     * A youth event and a money mission in one campaign (EG-602).
     *
     * Either side refuses with it: a youth event booked against a campaign
     * that pays a CASH mission (403, like its siblings on the tournament
     * create path), and a CASH mission bought for a campaign that holds a
     * youth event (409). A code mission never clashes.
     */
    SPONSOR_YOUTH_MONEY_MISSION,

    /**
     * An event the brand asked to add to a campaign is not on offer any more
     * (EG-605): not the brand's own, not scheduled, or already in a campaign,
     * most often because somebody else on the team added it first.
     *
     * Carried on a 409 and nothing was added: the request is all or nothing.
     * The client reloads the list of events it offers rather than retrying.
     */
    SPONSOR_EVENT_NOT_AVAILABLE,

    /**
     * An event cannot leave a draft campaign while one of the campaign's
     * missions names it (EG-605). Carried on a 409; the remedy is removing
     * those missions first, so the client says that.
     */
    SPONSOR_EVENT_HAS_MISSIONS,

    /**
     * An event starts after the term of the campaign it would join ends
     * (EG-627). The campaign is running and may still take events; this one
     * begins past the days the brand bought, and the campaign waits for every
     * event it holds, so taking it would stretch the term to the event.
     *
     * Carried on a 403 from the create wizard and on a 409 from the brand's
     * own picker, which also dims such rows before they are picked. Apart from
     * [SPONSOR_CAMPAIGN_NOT_LIVE] because the remedy is the event's date.
     */
    SPONSOR_EVENT_AFTER_TERM,

    /**
     * A Full (recorded) create, accept or search by a player who already holds
     * a Full seat (GR-PRES-18). Carried on a 409.
     *
     * One grant belongs to one room, so one "Stop sharing" must never lapse
     * two games. The client says so in its own words and lets go of the
     * capture its click asked for.
     */
    FULL_TABLE_HELD,

    /**
     * A join was refused because the joiner's rating is outside the range the
     * board's creator set (GR-PRES-19). Carried on a 403.
     *
     * The client shows such a board as closed to the viewer; this is what a
     * press that got through anyway — a stale page, a rating that moved —
     * is answered with.
     */
    RATING_OUT_OF_RANGE,

    /**
     * The caller's account stands under a BAN, so its wallet history and its
     * withdrawals are closed (EG-782). Carried on a 403. A FREEZE never draws
     * it: a frozen account keeps both.
     */
    ACCOUNT_BANNED,

    /**
     * A direct challenge to a player the caller has already challenged, while
     * that first one still waits for an answer (EG-800). Carried on a 400.
     *
     * The client names the player and points at the challenge already
     * waiting, rather than calling it a failure.
     */
    CHALLENGE_ALREADY_SENT,

    /**
     * The post-game coach is switched off or has no key (EG-794), or its
     * stream pool is full. Carried on a 503; the client hides the coach or
     * says to try again later.
     */
    COACH_UNAVAILABLE,

    /**
     * A coach question about a game still being played (EG-794). Carried on a
     * 409. The coach sees the engine's best moves, so it is never asked
     * anything before the game is over.
     */
    COACH_GAME_NOT_FINISHED,

    /**
     * A coach question about a round whose engine analysis is not READY yet
     * (EG-794). Carried on a 409; the client polls the analysis and asks once
     * it lands.
     */
    COACH_ANALYSIS_NOT_READY,

    /**
     * A coach question about a round the asker has not unlocked (EG-807).
     * Carried on a 402; the client offers the unlock for a credit.
     */
    ANALYSIS_LOCKED,

    /**
     * A coach question about an unlocked round whose questions are all used
     * (EG-807). Carried on a 402; the client offers ten more for a credit.
     */
    ANALYSIS_QUESTIONS_EXHAUSTED,

    /**
     * An unlock, or ten more questions, asked for with no credit left
     * (EG-807). Carried on a 402; the client offers the credit packs.
     */
    ANALYSIS_NO_CREDITS,

    /**
     * A credit pack the wallet's available balance cannot pay for (EG-807).
     * Carried on a 402, and nothing moved; the client offers a deposit.
     */
    ANALYSIS_INSUFFICIENT_FUNDS,

    /**
     * A purchase sent again under an idempotency key the player already
     * bought a different pack with (EG-807). Carried on a 409; nothing moved.
     */
    ANALYSIS_PURCHASE_KEY_REUSED,

    /**
     * A promotion that is not live: a draft, a closed campaign, or one outside
     * its period (EG-815). Carried on a 409; the client drops the campaign
     * from its list.
     */
    PROMO_NOT_LIVE,

    /**
     * A pawn asked for by a player who has not met the campaign's eligibility
     * rule yet (EG-815). Carried on a 409; the client shows the progress bar
     * and the reasons games did not count.
     */
    PROMO_NOT_ELIGIBLE,

    /**
     * An eligible player with every pawn they earned already spent (EG-815).
     * Carried on a 409; the client says how many more games earn the next.
     */
    PROMO_NO_PAWNS,

    /**
     * The campaign's attempts-per-day cap is reached for this UTC day
     * (EG-815). Carried on a 409; the client counts down to midnight UTC.
     */
    PROMO_DAILY_CAP,

    /**
     * The campaign is not offered in the caller's country — its own allowed
     * or blocked list, on top of the platform's real-money rule (EG-815).
     * Carried on a 403, next to `GEO_BLOCKED`.
     */
    PROMO_REGION_EXCLUDED,

    /**
     * A step on an attempt that has already ended — captured or promoted
     * (EG-815). Carried on a 409; the client shows the attempt's result.
     */
    PROMO_ATTEMPT_FINISHED,

    /**
     * A role an admin may not grant or revoke by hand: anything but ADMIN and
     * MODERATOR, or no role at all (EG-827). Carried on a 400.
     */
    ROLE_NOT_GRANTABLE,

    /**
     * An admin revoking their own ADMIN (EG-827). Carried on a 409; another
     * admin has to do it, so nobody locks themselves out by a slip.
     */
    ROLE_SELF_REVOKE,

    /**
     * A revoke that would leave no open account holding ADMIN (EG-827).
     * Carried on a 409; grant ADMIN to someone else first.
     */
    ROLE_LAST_ADMIN,

    /**
     * ADMIN or MODERATOR asked for an account the platform runs for itself —
     * a `SERVICE` account such as the deploy canary's players (EG-827).
     * Carried on a 409.
     */
    ROLE_SERVICE_ACCOUNT,

    /**
     * `POST /bot-games` while the player's previous bot game is still on
     * (EG-882). Carried on a 409 with that game's `gameId`; the client takes
     * the player back to it.
     */
    BOT_GAME_ACTIVE,

    /**
     * `POST /bot-games` for a variant the bots do not play — anything but
     * CLASSIC and ANTICHESS (EG-882). Carried on a 400.
     */
    BOT_VARIANT_UNSUPPORTED,
}
