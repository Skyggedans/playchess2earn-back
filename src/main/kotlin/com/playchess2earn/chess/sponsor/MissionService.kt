package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.MissionClaimDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionTemplateDto
import com.playchess2earn.chess.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.Date

/**
 * Progress and payment for sponsor missions.
 *
 * ### The one rule that matters most
 *
 * [record] writes progress as `max(progress, observed)` from an **absolute**
 * counter, never `progress + 1`. Every event that drives a mission re-publishes
 * — the module's own listeners are built on that assumption — and an increment
 * per delivery would pay a player twice for one afternoon. There is no
 * de-duplication table behind this; taking a maximum simply makes replay
 * harmless.
 *
 * ### Why the reward is committed before it is paid
 *
 * A claim reaching its threshold reserves [SponsorMission.rewardAmount] against
 * the mission's budget straight away. Without that, two hundred players hit the
 * bar at once on a budget of a hundred payouts and a hundred of them are shown
 * a Claim button that cannot work — which is exactly the silent failure the
 * design rules out.
 *
 * ### Three layers of idempotency on the payment
 *
 * The unique constraint on `(mission, user, period)` settles the race to create
 * a claim. [SponsorMissionClaimRepository.markPaid] is a conditional update, so
 * a second click finds zero rows and stops rather than retrying. And
 * [MoneyService.payFromReserve] refuses underneath if the hold cannot cover it.
 */
@Service
class MissionService(
    private val missionRepository: SponsorMissionRepository,
    private val claimRepository: SponsorMissionClaimRepository,
    private val campaignRepository: SponsorCampaignRepository,
    private val userRepository: UserRepository,
    private val guard: SponsorGuard,
    private val resolver: MissionCandidateResolver,
    private val moneyService: MoneyService,
    private val properties: SponsorProperties,
    private val moneyProperties: MoneyProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Folds one observation into every mission it could advance.
     *
     * Safe to call with the same signal any number of times.
     */
    @Transactional
    fun record(signal: MissionSignal) {
        val missions = missionsFor(signal)

        if (missions.isEmpty()) return

        val candidate = resolver.resolve(signal.userId, signal.tournamentId) ?: return
        val now = Instant.now()

        missions.forEach { mission ->
            runCatching { advance(mission, candidate, signal, now) }
                .onFailure { log.warn("Mission {} could not take a signal: {}", mission.id, it.message) }
        }
    }

    /**
     * Pays a claim its owner has come to collect.
     *
     * Eligibility is re-checked here and not only when the claim was created:
     * reputation can fall in between, and paying a farm account because it was
     * clean an hour ago is the same as having had no floor at all.
     */
    @Transactional
    fun claim(userId: Long, claimId: Long): SponsorMissionClaim {
        val claim = claimRepository.findById(claimId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such claim")

        if (claim.userId != userId) throw ApiException(HttpStatus.NOT_FOUND, "No such claim")

        if (claim.state != MissionClaimState.CLAIMABLE) {
            throw ApiException(HttpStatus.CONFLICT, "This reward is not waiting to be collected")
        }

        val mission = claim.mission
        val candidate = resolver.resolve(userId, mission.tournamentId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such claim")

        if (!MissionEligibility.evaluate(mission, candidate, Instant.now()).isEligible) {
            throw ApiException(HttpStatus.FORBIDDEN, "This reward is no longer available to you")
        }

        if (!mission.rewardType.isPayable) {
            throw ApiException(HttpStatus.CONFLICT, "This reward cannot be paid out yet")
        }

        // Read before the update, not after. `markPaid` clears the persistence
        // context, which detaches everything loaded so far — and `mission` holds
        // a lazy proxy to its campaign, so touching it afterwards would throw a
        // LazyInitializationException on the one path that moves money.
        val missionId = mission.id!!
        val campaignId = mission.campaign.id!!
        val funderId = mission.campaign.fundedByUserId
        val amount = claim.amount

        val player = userRepository.findById(userId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such claim")

        // The conditional update decides the race. Zero rows means another
        // request already paid it, which is a reason to stop rather than retry.
        if (claimRepository.markPaid(claimId, Date()) == 0) {
            throw ApiException(HttpStatus.CONFLICT, "This reward has already been collected")
        }

        if (isMoneyOn && funderId != null) {
            val isPaid = moneyService.payFromReserve(
                holderUserId = funderId,
                referenceType = MoneyService.REF_SPONSORSHIP,
                referenceId = campaignId.toString(),
                toUser = player,
                amount = amount,
                debitType = BalanceTxType.SPONSORSHIP_SPEND,
                creditType = BalanceTxType.MISSION_REWARD,
            )

            // The hold moved under us — another campaign path spent it, or the
            // brand's escrow was released early. Rolling back is the only
            // honest answer: the claim must not read PAID with nothing behind
            // it, and the mission must start saying "exhausted".
            if (!isPaid) {
                throw ApiException(HttpStatus.CONFLICT, "This campaign can no longer cover the reward")
            }
        }

        // Re-read for the same reason: the instance in hand is detached, and
        // its `copy` would touch the campaign proxy on the way out.
        val fresh = missionRepository.findById(missionId).orElseThrow()

        missionRepository.save(
            fresh.copy(
                paid = fresh.paid.add(amount),
                committed = fresh.committed.subtract(amount).max(BigDecimal.ZERO),
            ),
        )

        return claimRepository.findById(claimId).orElseThrow()
    }

    /** What this player can see and collect right now. */
    @Transactional(readOnly = true)
    fun openClaims(userId: Long): List<SponsorMissionClaim> =
        claimRepository.findAllByUserIdAndStateIn(
            userId,
            listOf(MissionClaimState.ACTIVE, MissionClaimState.CLAIMABLE),
        )

    /** The catalog, and whether this deployment can measure each entry. */
    fun catalog(): List<SponsorMissionTemplateDto> = MissionTemplate.entries.map {
        SponsorMissionTemplateDto(
            template = it.name,
            category = it.category.name,
            integrity = it.integrity.name,
            verify = it.verify.name,
            eventScoped = it.isEventScoped,
            defaultThreshold = it.defaultThreshold,
            thresholdSettable = it.isThresholdSettable,
            // Every template in the enum today has a listener behind it. The
            // flag exists so a template can be added ahead of its signal
            // without a brand being able to buy a mission that never completes.
            available = true,
        )
    }

    @Transactional(readOnly = true)
    fun list(slug: String, userId: Long, campaignId: Long): List<SponsorMissionDto> {
        guard.require(slug, userId, SponsorCapability.VIEW)

        return missionRepository.findAllByCampaignIdOrderByIdAsc(campaignId).map(::toDto)
    }

    /**
     * Buys a mission for a draft campaign.
     *
     * Only a draft: a live campaign has already had its mission budget
     * escrowed, and adding to it afterwards would advertise money nobody is
     * holding — the same rule that stops a campaign's own budget being edited
     * once it is funded.
     */
    @Transactional
    fun create(slug: String, userId: Long, campaignId: Long, dto: SponsorMissionCreateDto): SponsorMissionDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)
        val campaign = requireCampaign(access.sponsor.id!!, campaignId)

        if (!campaign.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "A launched campaign's missions are fixed")
        }

        val template = MissionTemplate.entries.firstOrNull { it.name == dto.template.trim().uppercase() }
            ?: throw ApiException(HttpStatus.BAD_REQUEST, "No such mission template")

        if (template.isEventScoped && dto.tournamentId.isNullOrBlank()) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That mission belongs to one event; name it")
        }

        val budget = normalize(dto.totalBudget)
        val reward = normalize(dto.rewardAmount)

        if (reward > budget) {
            throw ApiException(HttpStatus.BAD_REQUEST, "One reward cannot exceed the mission's whole budget")
        }

        val committed = campaign.committedMissions.add(budget)

        // The database holds this too; refusing here means a legible sentence
        // rather than a constraint violation.
        if (committed > campaign.missionBudget) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "That campaign has ${campaign.missionBudget.subtract(campaign.committedMissions)} left for missions",
            )
        }

        val saved = missionRepository.save(
            SponsorMission(
                campaign = campaign,
                tournamentId = dto.tournamentId?.takeIf { template.isEventScoped },
                template = template,
                status = SponsorMissionStatus.DRAFT,
                rewardType = MissionRewardType.CASH,
                rewardAmount = reward,
                threshold = if (template.isThresholdSettable) dto.threshold else template.defaultThreshold,
                capPerPlayer = dto.capPerPlayer,
                capPerDay = dto.capPerDay,
                totalBudget = budget,
                minReputation = dto.minReputation ?: properties.missionMinReputation,
                minAccountAgeDays = dto.minAccountAgeDays ?: properties.missionMinAccountAgeDays,
                requiresJoinedEvent = dto.requiresJoinedEvent,
            ),
        )

        campaignRepository.save(campaign.copy(committedMissions = committed))

        return toDto(saved)
    }

    /** Removes a mission from a draft campaign, and its budget with it. */
    @Transactional
    fun delete(slug: String, userId: Long, campaignId: Long, missionId: Long) {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)
        val campaign = requireCampaign(access.sponsor.id!!, campaignId)

        if (!campaign.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "A launched campaign's missions are fixed")
        }

        val mission = missionRepository.findById(missionId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        if (mission.campaign.id != campaignId) throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        missionRepository.delete(mission)

        campaignRepository.save(
            campaign.copy(
                committedMissions = campaign.committedMissions.subtract(mission.totalBudget).max(BigDecimal.ZERO),
            ),
        )
    }

    /**
     * Opens every mission of a campaign that just went live.
     *
     * Called from the campaign's own launch, in its transaction: a mission may
     * only start paying once the escrow behind it exists.
     */
    @Transactional
    fun activate(campaignId: Long) {
        missionRepository
            .findAllByCampaignIdOrderByIdAsc(campaignId)
            .filter { it.status == SponsorMissionStatus.DRAFT }
            .forEach { missionRepository.save(it.copy(status = SponsorMissionStatus.ACTIVE)) }
    }

    /** Closes every mission of a campaign that has finished. */
    @Transactional
    fun close(campaignId: Long) {
        missionRepository
            .findAllByCampaignIdOrderByIdAsc(campaignId)
            .filterNot { it.status.isTerminal }
            .forEach { mission ->
                missionRepository.save(
                    mission.copy(
                        status = SponsorMissionStatus.ENDED,
                        refunded = mission.totalBudget.subtract(mission.paid).max(BigDecimal.ZERO),
                        committed = BigDecimal.ZERO,
                    ),
                )

                // Anything reached but never collected lapses with the mission.
                // The money behind it goes back through the campaign's own
                // settlement, which releases the whole remaining hold.
                claimRepository
                    .findAllByMissionId(mission.id!!)
                    .filterNot { it.state.isTerminal }
                    .forEach {
                        claimRepository.save(
                            it.copy(state = MissionClaimState.EXPIRED, expiredAt = Date()),
                        )
                    }
            }
    }

    private fun requireCampaign(sponsorId: Long, campaignId: Long): SponsorCampaign {
        val campaign = campaignRepository.findById(campaignId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")

        if (campaign.sponsor.id != sponsorId) throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")

        return campaign
    }

    private fun normalize(amount: BigDecimal): BigDecimal =
        amount.max(BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP)

    fun toDto(mission: SponsorMission): SponsorMissionDto = SponsorMissionDto(
        id = mission.id!!,
        template = mission.template.name,
        category = mission.template.category.name,
        integrity = mission.template.integrity.name,
        status = mission.status.name,
        tournamentId = mission.tournamentId,
        rewardType = mission.rewardType.name,
        rewardAmount = mission.rewardAmount,
        threshold = mission.threshold,
        capPerPlayer = mission.capPerPlayer,
        capPerDay = mission.capPerDay,
        totalBudget = mission.totalBudget,
        paid = mission.paid,
        committed = mission.committed,
        refunded = mission.refunded,
        minReputation = mission.minReputation,
        minAccountAgeDays = mission.minAccountAgeDays,
        requiresJoinedEvent = mission.requiresJoinedEvent,
        claimsReached = claimRepository.countByMissionIdAndState(mission.id!!, MissionClaimState.CLAIMABLE) +
            claimRepository.countByMissionIdAndState(mission.id!!, MissionClaimState.PAID),
        claimsPaid = claimRepository.countByMissionIdAndState(mission.id!!, MissionClaimState.PAID),
    )

    fun toClaimDto(claim: SponsorMissionClaim): MissionClaimDto {
        val mission = claim.mission

        return MissionClaimDto(
            claimId = claim.id!!,
            missionId = mission.id!!,
            template = mission.template.name,
            category = mission.template.category.name,
            tournamentId = mission.tournamentId,
            state = claim.state.name,
            progress = claim.progress,
            threshold = mission.threshold,
            rewardType = mission.rewardType.name,
            rewardAmount = mission.rewardAmount,
            fundLeft = mission.available,
            fundTotal = mission.totalBudget,
            exhausted = mission.status == SponsorMissionStatus.EXHAUSTED,
        )
    }

    private fun advance(
        mission: SponsorMission,
        candidate: MissionCandidate,
        signal: MissionSignal,
        now: Instant,
    ) {
        if (!MissionEligibility.evaluate(mission, candidate, now).isEligible) return

        val period = periodFor(mission, now)
        val existing = claimRepository.findByMissionIdAndUserIdAndPeriod(mission.id!!, candidate.userId, period)

        if (existing != null && existing.state.isTerminal) return

        // Absolute, never incremented. See the class note. The template — not
        // the signal — decides what the number means: finishing is worth one,
        // playing N games is the count itself.
        val progress = maxOf(existing?.progress ?: 0, mission.template.progressFrom(signal))

        if (progress < mission.threshold) {
            save(mission, candidate.userId, period, existing, progress, MissionClaimState.ACTIVE, now)

            return
        }

        if (existing?.state == MissionClaimState.CLAIMABLE) return

        // Reserved at the moment the bar is reached, not at payment: a Claim
        // button that cannot work is worse than a mission that says it is out.
        if (!mission.canPromise(mission.rewardAmount)) {
            missionRepository.save(mission.copy(status = SponsorMissionStatus.EXHAUSTED))
            save(mission, candidate.userId, period, existing, progress, MissionClaimState.ACTIVE, now)

            return
        }

        missionRepository.save(mission.copy(committed = mission.committed.add(mission.rewardAmount)))
        save(mission, candidate.userId, period, existing, progress, MissionClaimState.CLAIMABLE, now)
    }

    private fun save(
        mission: SponsorMission,
        userId: Long,
        period: LocalDate,
        existing: SponsorMissionClaim?,
        progress: Int,
        state: MissionClaimState,
        now: Instant,
    ) {
        val becameClaimableAt = if (state == MissionClaimState.CLAIMABLE) Date.from(now) else null

        if (existing != null) {
            claimRepository.save(
                existing.copy(
                    state = state,
                    progress = progress,
                    amount = if (state == MissionClaimState.CLAIMABLE) mission.rewardAmount else existing.amount,
                    becameClaimableAt = becameClaimableAt ?: existing.becameClaimableAt,
                ),
            )

            return
        }

        // Two nodes can reach here for the same player on the same replayed
        // event. The unique constraint decides; a lost race is a claim that
        // already exists, which is the outcome we wanted anyway.
        runCatching {
            claimRepository.save(
                SponsorMissionClaim(
                    mission = mission,
                    userId = userId,
                    period = period,
                    state = state,
                    progress = progress,
                    amount = if (state == MissionClaimState.CLAIMABLE) mission.rewardAmount else BigDecimal.ZERO,
                    becameClaimableAt = becameClaimableAt,
                ),
            )
        }.onFailure { failure ->
            if (failure !is DataIntegrityViolationException) throw failure
        }
    }

    /**
     * A per-day mission keys its claim by the calendar day; anything else uses
     * the sentinel, so one unique constraint expresses both caps.
     */
    private fun periodFor(mission: SponsorMission, now: Instant): LocalDate =
        if (mission.capPerDay == null) {
            SponsorMissionClaim.ONCE
        } else {
            LocalDate.ofInstant(now, java.time.ZoneOffset.UTC)
        }

    private fun missionsFor(signal: MissionSignal): List<SponsorMission> {
        val templates = MissionTemplate.entries.filter { it.source == signal.kind }

        return templates.flatMap { template ->
            if (template.isEventScoped) {
                val tournamentId = signal.tournamentId ?: return@flatMap emptyList()

                missionRepository
                    .findAllByTournamentIdAndStatus(tournamentId, SponsorMissionStatus.ACTIVE)
                    .filter { it.template == template }
            } else {
                missionRepository.findAllByTemplateAndStatus(template, SponsorMissionStatus.ACTIVE)
            }
        }
    }

    private val isMoneyOn: Boolean get() = properties.enforce && moneyProperties.enforce
}
