package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.sponsor.dto.MissionClaimDto
import com.playchess2earn.chess.sponsor.dto.MissionPayoutSummaryDto
import com.playchess2earn.chess.sponsor.dto.MissionPushDto
import com.playchess2earn.chess.sponsor.dto.MissionPushKind
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionTemplateDto
import com.playchess2earn.chess.user.UserRepository
import java.time.ZoneOffset
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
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
    private val sponsorRepository: SponsorRepository,
    private val missionRepository: SponsorMissionRepository,
    private val claimRepository: SponsorMissionClaimRepository,
    private val promoCodeRepository: SponsorPromoCodeRepository,
    private val quizRepository: SponsorQuizRepository,
    private val campaignRepository: SponsorCampaignRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val userRepository: UserRepository,
    private val guard: SponsorGuard,
    private val gates: SponsorGates,
    private val catalog: MissionCatalog,
    private val resolver: MissionCandidateResolver,
    private val moneyService: MoneyService,
    private val properties: SponsorProperties,
    private val moneyProperties: MoneyProperties,
    private val clock: Clock,
    private val eventPublisher: ApplicationEventPublisher,
    private val fundThrottle: MissionFundThrottle,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Folds one observation into every mission it could advance.
     *
     * Safe to call with the same signal any number of times, on either side of
     * midnight: the period comes from when the thing happened, never from now.
     * Now is still what eligibility is judged at, as it is when the claim is
     * paid.
     */
    @Transactional
    fun record(signal: MissionSignal) {
        // In id order: each mission's budget row is locked by the promise
        // that reserves from it, and two signals locking two missions in
        // opposite orders would deadlock (EG-532).
        val missions = missionsFor(signal).sortedBy { it.id }

        if (missions.isEmpty()) return

        val candidate = resolver.resolve(signal.userId, signal.tournamentId) ?: return
        val now = clock.instant()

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
    fun claim(userId: Long, claimId: Long): MissionClaimDto {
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

        // The mission's row first, then this claim's own (EG-624). Both writers
        // of these two row types take them in that order: the campaign's close
        // ends the mission and expires its claims afterwards, so a claim that
        // took its own row first and reached for the mission's second made a
        // cycle Postgres broke by aborting one of them — usually the player's,
        // which reached them as a 500 and had to be collected again. Waiting
        // here instead, a claim crossing a close is refused in words.
        val _ = missionRepository.findByIdForUpdate(missionId)

        // The conditional update decides the race. Zero rows means another
        // request already paid it, which is a reason to stop rather than retry.
        if (claimRepository.markPaid(claimId, Date()) == 0) {
            throw ApiException(HttpStatus.CONFLICT, "This reward has already been collected")
        }

        // From promised to paid, on the mission's row as it stands and only if
        // its budget covers it (EG-532). A read-then-save let two claims
        // collected at once both write `paid` plus their own amount, and a
        // claim promised beyond the budget failed on the database's spend
        // check as "That value is already taken". Before any money moves; the
        // refusal rolls the claim back to CLAIMABLE.
        if (missionRepository.pay(missionId, amount) == 0) {
            throw ApiException(HttpStatus.CONFLICT, BUDGET_USED_UP)
        }

        // A code mission never touches escrow: its ceiling is the pool, and
        // handing one out is allocation rather than payment. Either way the
        // player is told whether anything reached them (EG-597): with brand
        // money off a cash claim is marked paid and nothing moves.
        val isCredited =
            if (mission.rewardType == MissionRewardType.PROMO_CODE) {
                allocateCode(missionId, userId)

                true
            } else if (isMoneyOn && funderId != null) {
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

                true
            } else {
                false
            }

        val paid = toClaimDto(claimRepository.findById(claimId).orElseThrow()).copy(credited = isCredited)

        // Last, once the money has moved: a refusal above rolls the claim
        // back, and the player must not have been told first. Nobody else is
        // told: paying turns a promise into a payment and leaves what the
        // fund has left as it was (EG-597).
        tellPlayer(userId, MissionPushKind.PAID, paid)

        return paid
    }

    /**
     * What this player can see and collect right now.
     *
     * Mapped in here, not by the caller: a claim's mission is a lazy proxy, and
     * a controller mapping a detached one would throw at request time — a 500
     * on a page every unit test says is fine, because a fake has no session to
     * be outside of.
     */
    /**
     * What this tournament's missions have paid out.
     *
     * Anonymous on purpose — the block sits on a public tournament page, and
     * the anti-farm rule this controller is otherwise built around is about
     * what one player can learn about their own opportunities, not about the
     * totals everyone in the event contributed to.
     */
    @Transactional(readOnly = true)
    fun payoutSummary(tournamentId: String): MissionPayoutSummaryDto {
        val missions = missionRepository.findAllByTournamentId(tournamentId)
        val since = Date.from(LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant())
        val row = claimRepository.payoutSummary(tournamentId, since)

        return MissionPayoutSummaryDto(
            claimedToday = row.getClaimedToday(),
            paidToday = row.getPaidToday(),
            paidTotal = row.getPaidTotal(),
            players = row.getPlayers(),
            // An event with no missions at all is not "closed" — there was
            // never anything to close, and the block does not render.
            closed = missions.isNotEmpty() && missions.all { it.status.isTerminal },
        )
    }

    @Transactional(readOnly = true)
    fun openClaims(userId: Long): List<MissionClaimDto> =
        claimRepository
            .findAllByUserIdAndStateIn(
                userId,
                listOf(MissionClaimState.ACTIVE, MissionClaimState.CLAIMABLE),
            )
            .map(::toClaimDto)

    @Transactional(readOnly = true)
    fun list(slug: String, userId: Long, campaignId: Long): List<SponsorMissionDto> {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)

        // The campaign has to be this brand's (EG-603). Membership of the
        // brand in the path alone let a member read any brand's missions —
        // budgets, rewards, where a quiz stands in review — by its id.
        val _ = requireCampaign(access.sponsor.id!!, campaignId)

        val rows = missionRepository.findAllByCampaignIdOrderByIdAsc(campaignId)
        val quizStatuses = quizStatusesOf(rows)

        return rows.map { toDto(it, quizStatuses) }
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

        // The brand's row first, as every writer of a campaign takes it
        // (EG-605): an event being taken out of the draft, or a youth event
        // being added, finishes before the checks below read either.
        val _ = sponsorRepository.findByIdForUpdate(access.sponsor.id!!)
        val campaign = requireCampaign(access.sponsor.id!!, campaignId)

        if (!campaign.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "A launched campaign's missions are fixed")
        }

        val template = MissionTemplate.entries.firstOrNull { it.name == dto.template.trim().uppercase() }
            ?: throw ApiException(HttpStatus.BAD_REQUEST, "No such mission template")

        if (!catalog.isAvailable(template)) {
            throw ApiException(HttpStatus.CONFLICT, "That mission is not on sale here")
        }

        if (template.isEventScoped && dto.tournamentId.isNullOrBlank()) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That mission belongs to one event; name it")
        }

        // The event has to be one this campaign holds (EG-603). Any id used to
        // pass, so a brand could pin a mission to another organiser's event,
        // or to one of its own that no campaign reports on.
        val tournamentId = dto.tournamentId?.takeIf { template.isEventScoped }

        if (tournamentId != null && campaignEventRepository.findByTournamentId(tournamentId)?.campaign?.id != campaign.id) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That event is not in this campaign")
        }

        // Gate 2 (EG-602): a youth event runs no money mission. Refused before
        // the budget is set aside, so there is nothing to give back.
        if (template.rewardType == MissionRewardType.CASH && gates.cashMissionRefusal(campaign.id!!) != null) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.SPONSOR_YOUTH_MONEY_MISSION,
                "This campaign has a youth event, so it cannot pay money missions",
            )
        }

        // A code mission's ceiling is its pool, not the campaign's money: it
        // never touches escrow, so it takes no budget and holds no reward
        // amount. Keeping the two shapes apart here is what stops a code
        // mission quietly reserving cash it will never pay.
        val codes = if (template.paysCode) cleanCodes(dto.promoCodes) else emptyList()

        if (template.paysCode && codes.isEmpty()) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A code mission needs codes to hand out")
        }

        val budget = if (template.paysCode) BigDecimal.ZERO else normalize(dto.totalBudget)
        val reward = if (template.paysCode) BigDecimal.ZERO else normalize(dto.rewardAmount)

        // The floor lives here rather than on the request (EG-615): a code
        // mission sends 0 for both by design, and only the template tells the
        // two apart. A money mission paying nothing, or out of nothing, would
        // advertise a reward nobody can collect.
        if (!template.paysCode && (reward < MIN_MONEY || budget < MIN_MONEY)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A money mission's reward and budget must each be at least 0.01")
        }

        if (reward > budget) {
            throw ApiException(HttpStatus.BAD_REQUEST, "One reward cannot exceed the mission's whole budget")
        }

        // Set aside on the campaign's row as it stands (EG-532): of two
        // missions created at once, the second is judged against the first's
        // budget. The database holds the ceiling too; refusing here means a
        // legible sentence rather than a constraint violation.
        if (campaignRepository.commitToMissions(campaign.id!!, budget) == 0) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "That campaign has ${campaign.missionBudget.subtract(campaign.committedMissions).max(BigDecimal.ZERO)} left for missions",
            )
        }

        val saved = missionRepository.save(
            SponsorMission(
                campaign = campaign,
                tournamentId = tournamentId,
                template = template,
                status = SponsorMissionStatus.DRAFT,
                rewardType = template.rewardType,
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

        codes.forEach { promoCodeRepository.save(SponsorPromoCode(mission = saved, code = it)) }

        return toDto(saved, quizStatusesOf(listOf(saved)))
    }

    /** Removes a mission from a draft campaign, and its budget with it. */
    @Transactional
    fun delete(slug: String, userId: Long, campaignId: Long, missionId: Long) {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)

        // The brand's row first, as buying a mission takes it: a draft read
        // before its launch committed would let a mission be taken out of a
        // live campaign whose escrow covers it (EG-606).
        val _ = sponsorRepository.findByIdForUpdate(access.sponsor.id!!)
        val campaign = requireCampaign(access.sponsor.id!!, campaignId)

        if (!campaign.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "A launched campaign's missions are fixed")
        }

        val mission = missionRepository.findById(missionId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        if (mission.campaign.id != campaignId) throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        missionRepository.delete(mission)
        campaignRepository.releaseFromMissions(campaignId, mission.totalBudget)
    }

    /**
     * Opens every mission of a campaign that just went live.
     *
     * Called from the campaign's own launch, in its transaction: a mission may
     * only start paying once the escrow behind it exists.
     */
    @Transactional
    fun activate(campaignId: Long) {
        missionRepository.activateDrafts(campaignId)
    }

    /** Closes every mission of a campaign that has finished. */
    @Transactional
    fun close(campaignId: Long) {
        missionRepository
            .findAllByCampaignIdOrderByIdAsc(campaignId)
            .filterNot { it.status.isTerminal }
            .forEach { mission ->
                // Read before the claims lapse: afterwards nobody holds an
                // open one, and the players who did are the ones to tell.
                val holders = claimRepository.openHolderIds(mission.id!!)

                // A conditional update: zero rows means another close got there
                // first, and the holders were told then.
                val hasEnded = missionRepository.end(mission.id!!) == 1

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

                // `ended`: their rows are gone, and a Claim button left on
                // one would only be refused. Not sent when this close changed
                // nothing — that frame has already gone out once.
                if (hasEnded) tellHolders(mission.id!!, holders)
            }
    }

    /**
     * Hands this player the next free code, or refuses.
     *
     * The pool is finite and the unique index on `(mission, player)` is what
     * makes "one code per person" true — two clicks half a second apart both
     * pass the state machine and only one wins here. A player who already holds
     * one keeps it rather than taking a second: a retry after a lost response
     * must show the same code, not burn another.
     *
     * Returns the code now held; the claim DTO re-reads it, so [claim] has no
     * use for the echo.
     */
    @IgnorableReturnValue
    private fun allocateCode(missionId: Long, userId: Long): SponsorPromoCode {
        promoCodeRepository.findByMissionIdAndClaimedByUserId(missionId, userId)?.let { return it }

        val free = promoCodeRepository.findFirstByMissionIdAndClaimedByUserIdIsNullOrderByIdAsc(missionId)
            ?: throw ApiException(HttpStatus.CONFLICT, "This mission has run out of codes")

        return runCatching {
            promoCodeRepository.save(free.copy(claimedByUserId = userId, claimedAt = Date()))
        }.getOrElse { failure ->
            if (failure !is DataIntegrityViolationException) throw failure

            // Lost the race to the unique index. Whichever code this player
            // ended up with is theirs.
            promoCodeRepository.findByMissionIdAndClaimedByUserId(missionId, userId)
                ?: throw ApiException(HttpStatus.CONFLICT, "This mission has run out of codes")
        }
    }

    /**
     * The brand's pasted codes, tidied.
     *
     * Duplicates are dropped rather than refused: a list pasted out of a
     * spreadsheet often has them, and the unique index would turn one into a
     * 500 on an otherwise fine mission.
     */
    private fun cleanCodes(raw: List<String>): List<String> = raw
        .map { it.trim() }
        .filter { it.isNotEmpty() && it.length <= 64 }
        .distinct()

    private fun requireCampaign(sponsorId: Long, campaignId: Long): SponsorCampaign {
        val campaign = campaignRepository.findById(campaignId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")

        if (campaign.sponsor.id != sponsorId) throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")

        return campaign
    }

    private fun normalize(amount: BigDecimal): BigDecimal =
        amount.max(BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP)

    /**
     * Where each quiz mission's quiz is in review, for all of [missions] in one
     * query. A quiz mission nobody has written a quiz for is a draft, as the
     * quiz endpoint itself answers; other templates are not in the map.
     */
    private fun quizStatusesOf(missions: List<SponsorMission>): Map<Long, SponsorQuizStatus> {
        val quizMissionIds = missions.filter { it.template == MissionTemplate.BRAND_QUIZ }.map { it.id!! }

        if (quizMissionIds.isEmpty()) return emptyMap()

        val written = quizRepository.findAllByMissionIdIn(quizMissionIds).associate { it.mission.id!! to it.status }

        return quizMissionIds.associateWith { written[it] ?: SponsorQuizStatus.DRAFT }
    }

    private fun toDto(
        mission: SponsorMission,
        quizStatuses: Map<Long, SponsorQuizStatus>,
    ): SponsorMissionDto = SponsorMissionDto(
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
        quizStatus = quizStatuses[mission.id!!]?.name,
    )

    private fun toClaimDto(claim: SponsorMissionClaim): MissionClaimDto {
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
            exhausted = mission.status.hasRunOut,
            // Only ever the code this player holds. A pool is not a thing to
            // hand somebody a view of.
            rewardCode = if (mission.rewardType == MissionRewardType.PROMO_CODE) {
                promoCodeRepository.findByMissionIdAndClaimedByUserId(mission.id!!, claim.userId)?.code
            } else {
                null
            },
            needsQuiz = mission.template == MissionTemplate.BRAND_QUIZ,
            needsConsent = mission.template == MissionTemplate.NEWSLETTER_OPT_IN,
        )
    }

    private fun advance(
        mission: SponsorMission,
        candidate: MissionCandidate,
        signal: MissionSignal,
        now: Instant,
    ) {
        if (!MissionEligibility.evaluate(mission, candidate, now).isEligible) return

        val period = periodFor(mission, signal.occurredAt)
        val existing = claimRepository.findByMissionIdAndUserIdAndPeriod(mission.id!!, candidate.userId, period)

        if (existing != null && existing.state.isTerminal) return

        // Absolute, never incremented. See the class note. The template — not
        // the signal — decides what the number means: finishing is worth one,
        // playing N games is the count itself.
        val progress = maxOf(existing?.progress ?: 0, mission.template.progressFrom(signal))
        val hasMoved = progress > (existing?.progress ?: 0)

        // Each frame below is told after the writes it announces (EG-597):
        // [record] keeps going past a mission that fails, and commits the
        // rest, so a frame sent before a failing write would announce one
        // that never happened. The frames themselves leave after the commit.
        if (progress < mission.threshold) {
            val saved = save(mission, candidate.userId, period, existing, progress, MissionClaimState.ACTIVE, now)

            if (hasMoved && saved != null) tellPlayer(candidate.userId, MissionPushKind.PROGRESS, toClaimDto(saved))

            return
        }

        if (existing?.state == MissionClaimState.CLAIMABLE) return

        // Reserved at the moment the bar is reached, not at payment: a Claim
        // button that cannot work is worse than a mission that says it is out.
        // A code mission has no money to reserve — what runs out is the pool.
        if (!promise(mission)) {
            // Zero rows: somebody else ran it out, or closed it, and told
            // the holders then.
            val hasRunOut = missionRepository.markExhausted(mission.id!!) == 1
            val saved = save(mission, candidate.userId, period, existing, progress, MissionClaimState.ACTIVE, now)

            if (hasMoved && saved != null) tellPlayer(candidate.userId, MissionPushKind.PROGRESS, toClaimDto(saved))
            if (hasRunOut) tellHolders(mission.id!!, otherHolders(mission.id!!, candidate.userId))

            return
        }

        val saved = save(mission, candidate.userId, period, existing, progress, MissionClaimState.CLAIMABLE, now)

        // Read once for both frames: they describe the same row at the same
        // moment, and this used to be two identical reads back to back.
        val fund = missionRepository.findFundById(mission.id!!)

        if (saved != null) tellPlayer(candidate.userId, MissionPushKind.CLAIMABLE, toClaimDto(saved), fund)

        // A code mission has no budget behind it — its ceiling is how many
        // codes the brand pasted in — so a FUND frame about it carries 0 of 0
        // and reads as exhausted. That is not a meter, it is a lie with
        // numbers in it.
        if (mission.rewardType.consumesBudget) {
            tellHolders(
                mission.id!!,
                otherHolders(mission.id!!, candidate.userId),
                fund,
                isMeterOnly = true,
            )
        }
    }

    /**
     * Writes this player's claim and returns it as saved, or null when
     * another node created it first: then there is nothing of ours to tell
     * anybody about.
     */
    private fun save(
        mission: SponsorMission,
        userId: Long,
        period: LocalDate,
        existing: SponsorMissionClaim?,
        progress: Int,
        state: MissionClaimState,
        now: Instant,
    ): SponsorMissionClaim? {
        val becameClaimableAt = if (state == MissionClaimState.CLAIMABLE) Date.from(now) else null

        if (existing != null) {
            return claimRepository.save(
                existing.copy(
                    state = state,
                    progress = progress,
                    amount = if (state == MissionClaimState.CLAIMABLE) mission.rewardAmount else existing.amount,
                    becameClaimableAt = becameClaimableAt ?: existing.becameClaimableAt,
                ),
            )
        }

        // Two nodes can reach here for the same player on the same replayed
        // event. The unique constraint decides; a lost race is a claim that
        // already exists, which is the outcome we wanted anyway.
        return runCatching {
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
        }.getOrNull()
    }

    /**
     * Tells [userId] where their own claim stands, once this transaction
     * commits (EG-597).
     *
     * The fund on the frame, and on the claim inside it, is read off the
     * mission's row and not off the claim's mission: that is the instance
     * the transaction loaded, and the conditional updates that move a
     * mission's money and status leave it as it was read.
     */
    private fun tellPlayer(
        userId: Long,
        kind: MissionPushKind,
        claim: MissionClaimDto,
        fund: SponsorMissionFund? = null,
    ) {
        val row = fund ?: missionRepository.findFundById(claim.missionId) ?: return

        eventPublisher.publishEvent(
            StompSendToUserEvent(userId.toString(), USER_MISSIONS, pushOf(kind, claim.missionId, row, claim)),
        )
    }

    /**
     * Tells [holders] what [missionId]'s fund has left, once this transaction
     * commits (EG-597).
     *
     * Only holders of an open claim on it ever hear this. No public topic: a
     * player who cannot earn from a mission must not learn it exists (the
     * anti-farm rule), and a paid or lapsed claim has nothing left to collect.
     *
     * [isMeterOnly] marks the frame nobody acts on — the running total after a
     * promise — which is throttled to one per mission per window on a popular
     * mission (EG-626). A mission that has run out or ended is not: players
     * decide what to do next on those, and a Claim button left on a mission
     * that is gone would only be refused.
     */
    private fun tellHolders(
        missionId: Long,
        holders: Collection<Long>,
        fund: SponsorMissionFund? = null,
        isMeterOnly: Boolean = false,
    ) {
        if (holders.isEmpty()) return

        if (isMeterOnly && !fundThrottle.isWindowOpen(missionId)) return

        val row = fund ?: missionRepository.findFundById(missionId) ?: return
        val push = pushOf(MissionPushKind.FUND, missionId, row, claim = null)

        holders.forEach { eventPublisher.publishEvent(StompSendToUserEvent(it.toString(), USER_MISSIONS, push)) }
    }

    /** Who else holds an open claim on [missionId]: [actorId] hears about their own claim instead. */
    private fun otherHolders(
        missionId: Long,
        actorId: Long,
    ): List<Long> = claimRepository.openHolderIds(missionId).filterNot { it == actorId }

    private fun pushOf(
        kind: MissionPushKind,
        missionId: Long,
        fund: SponsorMissionFund,
        claim: MissionClaimDto?,
    ): MissionPushDto {
        val total = fund.getTotalBudget()
        val left = missionFundLeft(total, fund.getPaid(), fund.getCommitted())
        val isExhausted = fund.getStatus().hasRunOut

        return MissionPushDto(
            kind = kind,
            missionId = missionId,
            claim = claim?.copy(fundLeft = left, fundTotal = total, exhausted = isExhausted),
            fundLeft = left,
            fundTotal = total,
            exhausted = isExhausted,
            ended = fund.getStatus().isTerminal,
        )
    }

    /**
     * Promises one more player this reward, if it still fits.
     *
     * Two ceilings, one question: cash comes out of a budget, a code comes out
     * of a pool. Both run out, and both must say so rather than showing a Claim
     * button that fails. The budget is judged and reserved in one conditional
     * update on the mission's row as it stands (EG-532): judged on the
     * instance in hand, two players reaching the bar at once both found room
     * and one promise was lost.
     */
    private fun promise(mission: SponsorMission): Boolean =
        if (mission.rewardType.consumesBudget) {
            missionRepository.promise(mission.id!!, mission.rewardAmount) == 1
        } else {
            promoCodeRepository.countByMissionIdAndClaimedByUserIdIsNull(mission.id!!) > 0
        }

    /**
     * A per-day mission keys its claim by the calendar day; anything else uses
     * the sentinel, so one unique constraint expresses both caps.
     *
     * The day the thing happened, not the day its event arrived. A delivery
     * after UTC midnight keyed by its own arrival would open a second day's
     * claim for one afternoon's play, and pay it (EG-545).
     */
    private fun periodFor(mission: SponsorMission, occurredAt: Instant): LocalDate =
        if (mission.capPerDay == null) {
            SponsorMissionClaim.ONCE
        } else {
            LocalDate.ofInstant(occurredAt, java.time.ZoneOffset.UTC)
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

    companion object {
        /** The refusal of a claim the mission's budget can no longer cover (EG-532, owner decision 2). */
        const val BUDGET_USED_UP = "This campaign's reward budget is used up"

        /** A player's own mission frames, under `/topic/user/{id}` (EG-597). */
        private const val USER_MISSIONS = "/missions"

        /** The least a money mission's reward, and its budget, can each be: one hundredth. */
        private val MIN_MONEY = BigDecimal("0.01")
    }
}
