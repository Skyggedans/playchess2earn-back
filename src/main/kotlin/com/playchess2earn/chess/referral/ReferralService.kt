package com.playchess2earn.chess.referral

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.shared.event.ReferralActivatedEvent
import com.playchess2earn.chess.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.time.Instant
import java.util.*

/**
 * Write side of the referral programme: issuing codes, attributing invitees,
 * and accruing the referrer's reward once an invitee plays for real.
 */
@Service
class ReferralService(
    private val userRepository: UserRepository,
    private val referralCodeRepository: ReferralCodeRepository,
    private val referralRepository: ReferralRepository,
    private val referralVisitRepository: ReferralVisitRepository,
    private val properties: ReferralProperties,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * The user's code, issuing one on first use. Mirrors
     * `UserSettingsService.settingsFor`: nobody needs a code until they open the
     * tab, so there is nothing to backfill and no signup path to touch.
     */
    @Transactional
    fun codeFor(user: User): ReferralCode {
        val userId =
            user.id
                ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        return referralCodeRepository.findByUserId(userId) ?: issueCode(user)
    }

    /**
     * Attribute [invitee] to whoever owns [code].
     *
     * The guards, and what each is actually for:
     *  - self-referral: you cannot pay yourself for arriving;
     *  - already attributed: `uq_referrals_invitee` makes this once-ever, not
     *    once-per-window — an account has exactly one origin story;
     *  - attribution window: the claim is client-driven, so this is what stops a
     *    long-established account from retroactively crediting a friend.
     */
    @Transactional
    fun attribute(
        invitee: User,
        code: String,
    ) {
        val inviteeId =
            invitee.id
                ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        val referralCode =
            referralCodeRepository.findByCode(code)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such referral code")

        val referrerId = referralCode.user.id

        if (referrerId == inviteeId) {
            throw ApiException(HttpStatus.CONFLICT, "Cannot refer yourself")
        }

        if (referralRepository.findByInviteeId(inviteeId) != null) {
            throw ApiException(HttpStatus.CONFLICT, "Account is already attributed to a referrer")
        }

        if (!withinAttributionWindow(invitee)) {
            throw ApiException(HttpStatus.CONFLICT, "Referral window has closed for this account")
        }

        referralRepository.save(
            Referral(
                referrer = referralCode.user,
                invitee = invitee,
                code = referralCode.code,
                status = ReferralStatus.JOINED,
            ),
        )
    }

    /**
     * An invitee finished a paid game. The first one turns their referral ACTIVE
     * and accrues the referrer's reward.
     *
     * Idempotent by design, not by accident: `GameService.saveGame` re-runs for
     * every rematch round on an already-terminal game, so this is called again
     * long after the reward is paid. The ACTIVE check is what keeps one friend
     * worth one reward.
     */
    @Transactional
    fun recordPaidGameFinished(inviteeId: Long) {
        val referral = referralRepository.findByInviteeId(inviteeId) ?: return

        if (referral.status == ReferralStatus.ACTIVE) {
            return
        }

        val now = Instant.now()

        referralRepository.save(
            referral.copy(
                status = ReferralStatus.ACTIVE,
                rewardAmount = properties.referrerReward,
                friendBonusAmount = properties.friendBonus,
                activatedAt = Date.from(now),
                availableAt = Date.from(now.plus(properties.clearingWindow)),
            ),
        )

        // Inside the guard, so it inherits the idempotency the guard already
        // gives: one friend, one activation, one event — however many times a
        // rematch round re-runs the caller.
        eventPublisher.publishEvent(
            ReferralActivatedEvent(
                referrerUserId = referral.referrer.id!!,
                inviteeUserId = inviteeId,
                occurredAt = now.toEpochMilli(),
            ),
        )
    }

    @IgnorableReturnValue
    @Transactional
    fun setLeaderboardPrivacy(
        user: User,
        privacy: LeaderboardPrivacy,
    ): ReferralCode = referralCodeRepository.save(codeFor(user).copy(leaderboardPrivacy = privacy))

    /**
     * Record a link open. Unknown codes are dropped silently — this is a public
     * endpoint and a display metric; telling a caller which codes exist would be
     * the only thing a 404 here achieved.
     */
    @Transactional
    fun recordVisit(
        code: String,
        ip: String?,
        userAgent: String?,
    ) {
        if (!referralCodeRepository.existsByCode(code)) {
            return
        }

        val visitorKey = visitorKey(ip, userAgent)

        if (referralVisitRepository.existsByCodeAndVisitorKey(code, visitorKey)) {
            return
        }

        // Two devices can race the existsBy check; the unique constraint settles
        // it and a lost race is simply a visit already counted.
        val _ = runCatching {
            referralVisitRepository.save(ReferralVisit(code = code, visitorKey = visitorKey))
        }
    }

    /**
     * Issue a code for [user], stepping past any already taken.
     *
     * Collisions here are ordinary and *deterministic* — `pawn_stars99` and
     * `pawnstars99` derive to the same code whenever both exist — so
     * [ReferralCodeRepository.existsByCode] resolves them reliably.
     *
     * Two signups racing the same derived code in the same instant is the one
     * case this does not cover: `uq_referral_codes_code` rejects the loser and
     * the request fails. Deliberately left to fail rather than retried in-place:
     * a constraint violation marks the transaction rollback-only, so a catch
     * here could not commit anything afterwards, and the honest fix
     * (REQUIRES_NEW) does not apply through a self-invocation. Codes are issued
     * once per user, so the window is a few microseconds once in a lifetime, and
     * the next request re-issues cleanly.
     */
    private fun issueCode(user: User): ReferralCode {
        val preferred = ReferralCodeGenerator.derive(user.nickname, properties.codeMinLength)

        val code =
            generateSequence(preferred) { ReferralCodeGenerator.withSuffix(preferred) }
                .take(MAX_CODE_ATTEMPTS)
                .firstOrNull { !referralCodeRepository.existsByCode(it) }
                ?: throw ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not issue a referral code")

        return referralCodeRepository.save(ReferralCode(user = user, code = code))
    }

    private fun withinAttributionWindow(invitee: User): Boolean {
        val createdAt = invitee.createdAt?.toInstant() ?: return false

        return createdAt.isAfter(Instant.now().minus(properties.attributionWindow))
    }

    /**
     * A salted digest of IP + User-Agent: enough to collapse a repeat open from
     * one device, without keeping either at rest. Not an identity — two people
     * behind one NAT share a key, and that is the intended trade for a counter
     * that gates nothing.
     */
    private fun visitorKey(
        ip: String?,
        userAgent: String?,
    ): String {
        val raw = "${properties.visitorKeySalt}|${ip.orEmpty()}|${userAgent.orEmpty()}"

        return MessageDigest
            .getInstance("SHA-256")
            .digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MAX_CODE_ATTEMPTS = 5
    }
}
