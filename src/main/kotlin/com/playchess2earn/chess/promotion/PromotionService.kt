package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.collusion.CollusionPeerService
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.promotion.dto.PrizeLineDto
import com.playchess2earn.chess.promotion.dto.PromotionAttemptDto
import com.playchess2earn.chess.promotion.dto.PromotionDetailDto
import com.playchess2earn.chess.promotion.dto.PromotionPrizeDto
import com.playchess2earn.chess.promotion.dto.PromotionProgressDto
import com.playchess2earn.chess.promotion.dto.PromotionStepDto
import com.playchess2earn.chess.promotion.dto.PromotionStepResultDto
import com.playchess2earn.chess.promotion.dto.PromotionSummaryDto
import com.playchess2earn.chess.promotion.dto.WinnerDto
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Promotions as a player sees them (EG-815): the live campaigns, where the
 * caller stands in one, and the draw itself.
 *
 * Every outcome is the server's. The client names the attempt and its own key
 * for the request and nothing else; the roll comes from [PromotionRandom]
 * (SecureRandom in production) and is written down with the step it decided.
 * A request repeated with the same key hands back what the first one drew.
 *
 * Refusals that move no money are answered before any lock: the gates, the
 * campaign's status, eligibility. Then, in the one order every writer takes
 * them in: participant (a start) or attempt (a step), then the campaign (a
 * prize).
 */
@Service
class PromotionService(
    private val campaignRepository: PromotionCampaignRepository,
    private val participantRepository: PromotionParticipantRepository,
    private val attemptRepository: PromotionAttemptRepository,
    private val stepRepository: PromotionStepRepository,
    private val prizeRepository: PromotionPrizeRepository,
    private val roundRepository: PromotionRoundRepository,
    private val collusionPeerService: CollusionPeerService,
    private val prizeService: PromotionPrizeService,
    private val gate: PromotionGate,
    private val random: PromotionRandom,
    private val clock: Clock,
) {
    /** Campaigns open right now, soonest-ending last; with the viewer's standing when signed in. */
    @Transactional(readOnly = true)
    fun liveCampaigns(viewerId: Long?): List<PromotionSummaryDto> {
        val now = clock.instant()

        return campaignRepository
            .findAllByStatusOrderByStartsAtAscIdAsc(PromotionStatus.ACTIVE)
            .filter { it.isLive(now) }
            .map { campaign ->
                PromotionSummaryDto(
                    id = campaign.id!!,
                    name = campaign.name,
                    description = campaign.description,
                    artUrl = campaign.artUrl,
                    mechanic = campaign.mechanic,
                    startsAt = campaign.startsAt.toEpochMilli(),
                    endsAt = campaign.endsAt.toEpochMilli(),
                    progress = viewerId?.let { progressDto(campaign, it) },
                )
            }
    }

    /** A published campaign — live, ended or closed; a draft is nobody's but the admins'. */
    @Transactional(readOnly = true)
    fun detail(
        campaignId: Long,
        viewerId: Long?,
    ): PromotionDetailDto {
        val campaign = published(campaignId)
        val prizes = campaign.prizes

        return PromotionDetailDto(
            id = campaignId,
            name = campaign.name,
            description = campaign.description,
            artUrl = campaign.artUrl,
            mechanic = campaign.mechanic,
            status = campaign.status.name,
            startsAt = campaign.startsAt.toEpochMilli(),
            endsAt = campaign.endsAt.toEpochMilli(),
            live = campaign.isLive(clock.instant()),
            wageringMultiplier = campaign.wageringMultiplier,
            bonusExpiryDays = campaign.bonusExpiryDays,
            prizes =
                prizes.map {
                    PrizeLineDto(
                        tier = it.tier.name,
                        kind = it.kind.name,
                        amountUsd = it.amountUsd.takeIf { _ -> it.kind == PrizeKind.CASH },
                        fallbackCredits = it.fallbackCredits,
                    )
                },
            odds = PublishedOdds.of(campaign.pawnPromotion, prizes),
            winners = winners(campaignId),
            progress = viewerId?.let { progressDto(campaign, it) },
        )
    }

    @Transactional(readOnly = true)
    fun progress(
        campaignId: Long,
        userId: Long,
    ): PromotionProgressDto = progressDto(published(campaignId), userId)

    @Transactional(readOnly = true)
    fun attempt(
        campaignId: Long,
        attemptId: Long,
        userId: Long,
    ): PromotionAttemptDto = ownAttempt(campaignId, attemptId, userId).toDto()

    /**
     * Puts a pawn on the board and spends one the player earned.
     *
     * A retry with the same [clientAttemptId] hands back the attempt it
     * started. While a pawn is still on the board, a start of any key hands
     * that one back too: one pawn at a time, and a client that lost track of
     * it finds it again rather than spending another.
     */
    @Transactional
    fun start(
        campaignId: Long,
        user: User,
        clientAttemptId: String,
    ): PromotionAttemptDto {
        val campaign = findCampaign(campaignId)

        gate.requireMayTakePart(user, campaign)

        val now = clock.instant()

        if (!campaign.isLive(now)) throw notLive()

        val userId = user.id!!
        val progress = eligibility(campaign, userId, now)

        if (!progress.isEligible) {
            throw CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.PROMO_NOT_ELIGIBLE, "You have not qualified for this promotion yet")
        }

        val _ = participantRepository.insertIfAbsent(campaignId, userId)
        val participantId = checkNotNull(participantRepository.findByCampaignIdAndUserId(campaignId, userId)).id!!
        val participant = checkNotNull(campaignRepository.findParticipantForUpdate(participantId))

        attemptRepository.findByCampaignIdAndUserIdAndClientAttemptId(campaignId, userId, clientAttemptId)?.let { return it.toDto() }

        attemptRepository
            .findFirstByCampaignIdAndUserIdAndStatusOrderByStartedAtDescIdDesc(campaignId, userId, PromotionAttemptStatus.IN_PROGRESS)
            ?.let { return it.toDto() }

        val allowance = AttemptAllowance.of(campaign.attempts, progress, participant.attemptsUsed, startedToday(campaignId, userId, now))

        if (allowance.available <= 0) {
            throw CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.PROMO_NO_PAWNS, "You have no pawns left to play")
        }

        if (allowance.isDailyCapReached) {
            throw CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.PROMO_DAILY_CAP, "You have played today's pawns")
        }

        val _ = participantRepository.saveAndFlush(participant.copy(attemptsUsed = participant.attemptsUsed + 1))

        return attemptRepository
            .save(
                PromotionAttempt(
                    campaignId = campaignId,
                    userId = userId,
                    clientAttemptId = clientAttemptId,
                    startedAt = now,
                ),
            ).toDto()
    }

    /**
     * Advances the pawn one rank, or loses it: the server rolls, writes the
     * step down, and issues whatever it won.
     *
     * A pawn on the board may be played on after the campaign's end — it was
     * started while it was live — but not once an admin has closed it.
     */
    @Transactional
    fun step(
        campaignId: Long,
        attemptId: Long,
        user: User,
        clientStepId: String,
    ): PromotionStepResultDto {
        val campaign = findCampaign(campaignId)
        val userId = user.id ?: throw ApiException(HttpStatus.FORBIDDEN, "Sign in to take part")
        val _ = ownAttempt(campaignId, attemptId, userId)

        gate.requireMayTakePart(user, campaign)

        if (campaign.status != PromotionStatus.ACTIVE) throw notLive()

        val attempt = checkNotNull(campaignRepository.findAttemptForUpdate(attemptId))

        stepRepository.findByAttemptIdAndClientStepId(attemptId, clientStepId)?.let { done ->
            return PromotionStepResultDto(
                step = done.toDto(),
                prizes = prizeRepository.findByStepId(done.id!!).map { it.toDto() },
                attempt = attempt.toDto(),
            )
        }

        if (attempt.status != PromotionAttemptStatus.IN_PROGRESS) {
            throw CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.PROMO_ATTEMPT_FINISHED, "This pawn has finished its run")
        }

        val draw = PawnPromotionMechanic.step(attempt.rank, campaign.pawnPromotion, random)
        val step =
            stepRepository.save(
                PromotionStep(
                    attemptId = attemptId,
                    stepNumber = attempt.rank - PawnPromotionConfig.START_RANK + 1,
                    clientStepId = clientStepId,
                    fromRank = attempt.rank,
                    roll = draw.roll,
                    outcome = draw.outcome,
                    pieceRoll = draw.pieceRoll,
                    promotedTier = draw.promotedTier,
                ),
            )
        val prizes = mutableListOf<PromotionPrize>()

        if (draw.outcome == PromotionStepOutcome.GIFT) prizes += prizeService.issue(campaignId, attempt, step, PrizeTier.GIFT, user)

        draw.promotedTier?.let { prizes += prizeService.issue(campaignId, attempt, step, it, user) }

        val status =
            when {
                draw.outcome == PromotionStepOutcome.CAPTURED -> PromotionAttemptStatus.CAPTURED
                draw.isPromoted -> PromotionAttemptStatus.PROMOTED
                else -> PromotionAttemptStatus.IN_PROGRESS
            }
        val updated =
            attemptRepository.saveAndFlush(
                attempt.copy(
                    status = status,
                    rank = draw.rank,
                    promotedTier = draw.promotedTier,
                    finishedAt = if (status == PromotionAttemptStatus.IN_PROGRESS) null else clock.instant(),
                ),
            )

        return PromotionStepResultDto(
            step = step.toDto(),
            prizes = prizes.map { it.toDto() },
            attempt = updated.toDto(),
        )
    }

    private fun findCampaign(campaignId: Long): PromotionCampaign =
        campaignRepository.findById(campaignId).orElse(null) ?: throw ApiException(HttpStatus.NOT_FOUND, "No such promotion")

    private fun published(campaignId: Long): PromotionCampaign =
        findCampaign(campaignId).takeIf { it.status != PromotionStatus.DRAFT }
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such promotion")

    private fun ownAttempt(
        campaignId: Long,
        attemptId: Long,
        userId: Long,
    ): PromotionAttempt =
        attemptRepository
            .findById(attemptId)
            .orElse(null)
            ?.takeIf { it.campaignId == campaignId && it.userId == userId }
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such attempt")

    private fun notLive(): CodedApiException =
        CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.PROMO_NOT_LIVE, "This promotion is not running")

    /** The player's rounds in the campaign period so far, counted against its rule. */
    private fun eligibility(
        campaign: PromotionCampaign,
        userId: Long,
        now: Instant,
    ): EligibilityProgress {
        val rule = campaign.eligibility
        val until = if (now.isBefore(campaign.endsAt)) now else campaign.endsAt
        val rounds =
            if (!until.isAfter(campaign.startsAt)) {
                emptyList()
            } else {
                roundRepository
                    .finishedRounds(userId, FINISHED, campaign.startsAt, until)
                    .map {
                        CountableRound(
                            gameId = it.getGameId(),
                            roundNumber = it.getRoundNumber(),
                            opponentId = it.getOpponentId(),
                            halfMoves = it.getHalfMoves(),
                            bet = it.getBet() ?: BigDecimal.ZERO,
                            gameType = it.getGameType(),
                            annulled = it.getAnnulled(),
                            opponentIsService = it.getOpponentService(),
                        )
                    }
            }
        val linked = if (rule.excludeLinkedOpponents && rounds.isNotEmpty()) collusionPeerService.peersOf(userId) else emptySet()

        return EligibilityCounter.count(rule, rounds, linked)
    }

    private fun startedToday(
        campaignId: Long,
        userId: Long,
        now: Instant,
    ): Int {
        val midnight = now.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()

        return attemptRepository.countByCampaignIdAndUserIdAndStartedAtGreaterThanEqual(campaignId, userId, midnight).toInt()
    }

    private fun progressDto(
        campaign: PromotionCampaign,
        userId: Long,
    ): PromotionProgressDto {
        val now = clock.instant()
        val campaignId = campaign.id!!
        val progress = eligibility(campaign, userId, now)
        val used = participantRepository.findByCampaignIdAndUserId(campaignId, userId)?.attemptsUsed ?: 0
        val allowance = AttemptAllowance.of(campaign.attempts, progress, used, startedToday(campaignId, userId, now))
        val open =
            attemptRepository.findFirstByCampaignIdAndUserIdAndStatusOrderByStartedAtDescIdDesc(
                campaignId,
                userId,
                PromotionAttemptStatus.IN_PROGRESS,
            )

        return PromotionProgressDto(
            counted = progress.counted,
            required = progress.required,
            distinctOpponents = progress.distinctOpponents,
            requiredDistinctOpponents = progress.requiredDistinctOpponents,
            eligible = progress.isEligible,
            excluded = progress.excluded.mapKeys { it.key.name },
            pawnsEarned = allowance.earned,
            pawnsUsed = allowance.used,
            pawnsAvailable = allowance.available,
            attemptsToday = allowance.startedToday,
            dailyCap = allowance.dailyCap,
            gamesToNextPawn = allowance.gamesToNextPawn,
            canStart = campaign.isLive(now) && allowance.canStart,
            openAttemptId = open?.id,
        )
    }

    private fun winners(campaignId: Long): List<WinnerDto> =
        prizeRepository.recentWinners(campaignId, WINNERS_FEED).map {
            WinnerDto(
                nickname = if (it.getShown()) it.getNickname() else PromotionNickname.mask(it.getNickname()),
                masked = !it.getShown(),
                tier = it.getTier(),
                amountUsd = it.getPaidUsd(),
                credits = it.getCredits(),
                wonAt = it.getWonAt().time,
            )
        }

    private fun PromotionAttempt.toDto(): PromotionAttemptDto {
        val attemptId = id!!

        return PromotionAttemptDto(
            id = attemptId,
            campaignId = campaignId,
            clientAttemptId = clientAttemptId,
            status = status.name,
            rank = rank,
            promotedTier = promotedTier?.name,
            startedAt = startedAt.toEpochMilli(),
            finishedAt = finishedAt?.toEpochMilli(),
            steps = stepRepository.findAllByAttemptIdOrderByStepNumberAsc(attemptId).map { it.toDto() },
            prizes = prizeRepository.findAllByAttemptId(attemptId).map { it.toDto() },
        )
    }

    private fun PromotionStep.toDto(): PromotionStepDto =
        PromotionStepDto(
            stepNumber = stepNumber,
            fromRank = fromRank,
            toRank = if (outcome == PromotionStepOutcome.CAPTURED) fromRank else fromRank + 1,
            outcome = outcome.name,
            roll = roll,
            promotedTier = promotedTier?.name,
        )

    private fun PromotionPrize.toDto(): PromotionPrizeDto =
        PromotionPrizeDto(
            tier = tier.name,
            kind = kind.name,
            amountUsd = paidAmountUsd,
            credits = credits,
            fallbackReason = fallbackReason?.name,
            bonusGrantId = bonusGrantId,
        )

    private companion object {
        val FINISHED = GameStatus.FINISHED.map { it.name }

        const val WINNERS_FEED = 20
    }
}
