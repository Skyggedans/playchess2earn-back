package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.tournament.dto.TournamentConfigDto
import com.playchess2earn.chess.tournament.dto.TournamentCreateDto
import com.playchess2earn.chess.user.User
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Every write to a tournament goes through here.
 *
 * The one writer, deliberately: registration, escrow and the player row have to
 * move together, and spreading that across the query service or the controller
 * is how a paid seat ends up taken without the money, or the other way round.
 *
 * Order of refusal on the money path mirrors `PuzzleService.startSession` —
 * refuse the tournament, then the eligibility, then the seat, and only then take
 * the money. An entry fee must never be escrowed against a join that was going
 * to fail anyway.
 */
@Service
class TournamentService(
    private val tournamentRepository: TournamentRepository,
    private val tournamentPlayerRepository: TournamentPlayerRepository,
    private val tournamentReminderRepository: TournamentReminderRepository,
    private val tournamentEntrantResolver: TournamentEntrantResolver,
    private val moneyService: MoneyService,
    private val responsibleGuard: ResponsibleGuard,
    private val moneyProperties: MoneyProperties,
    private val properties: TournamentProperties,
    private val guard: TournamentGuard,
    private val settlementService: TournamentSettlementService,
    private val sponsorPort: SponsorPort,
) {
    /**
     * Creates a tournament and, for a money model, escrows the organizer's
     * deposit immediately. A guaranteed prize fund that is only promised is not
     * guaranteed — the lobby advertises the number, so the money is held before
     * the row is visible.
     */
    @Transactional
    fun create(
        organizer: User,
        dto: TournamentCreateDto,
    ): Tournament {
        val now = Instant.now()
        val startsAt = Instant.ofEpochMilli(dto.startsAt)

        validateSchedule(startsAt, dto, now)
        validateField(dto)
        validateOrganizerQuota(organizer, now)

        val fundAmounts = dto.prizeFund.filter { it > BigDecimal.ZERO }

        // Validated against what was asked for, not against what it will be
        // downgraded to. Checking the resolved model meant an entry fee far
        // above the maximum was answered with a 201 and a free tournament
        // instead of a 400 — the money switches silenced the validator as well
        // as the money.
        validateMoney(dto.prizeModel, dto, fundAmounts)

        val prizeModel = resolvePrizeModel(dto.prizeModel)

        val fundTotal =
            if (prizeModel == TournamentPrizeModel.FUNDED) {
                fundAmounts.fold(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP)
            } else {
                BigDecimal.ZERO
            }
        val funding = resolveSponsorFunding(organizer, dto, startsAt)
        val sponsorAmount = sponsorBoostFor(funding, dto)
        val splitBps = parseSplit(properties.defaultSplitBps)

        val tournament =
            tournamentRepository.save(
                Tournament(
                    name = dto.name.trim(),
                    slug = uniqueSlug(),
                    visibility = dto.visibility,
                    inviteToken =
                        TournamentIdGenerator
                            .generateInviteToken()
                            .takeIf { dto.visibility == TournamentVisibility.PRIVATE },
                    organizer = organizer,
                    clubOnly = dto.clubOnly,
                    variant = dto.variant,
                    speed = SpeedClassifier.classify(dto.timeLimit, dto.timeBaseMs, dto.timeIncrementMs),
                    timeLimit = dto.timeLimit,
                    timeBaseMs = dto.timeBaseMs,
                    timeIncrementMs = dto.timeIncrementMs,
                    startsAt = startsAt,
                    endsAt = startsAt.plus(Duration.ofMinutes(dto.durationMins.toLong())),
                    durationMins = dto.durationMins,
                    maxPlayers = dto.maxPlayers,
                    minPlayers = dto.minPlayers.coerceAtLeast(properties.minPlayers),
                    lateJoinUntil = dto.lateJoinMins?.let { startsAt.plus(Duration.ofMinutes(it.toLong())) },
                    minGamesPlayed = dto.minGamesPlayed,
                    minReputation = dto.minReputation,
                    ratingMin = dto.ratingMin,
                    ratingMax = dto.ratingMax,
                    allowVoice = dto.allowVoice,
                    recordingMode = dto.recordingMode,
                    youth = dto.youth,
                    prizeModel = prizeModel,
                    entryFee = if (prizeModel.chargesEntry) dto.entryFee else BigDecimal.ZERO,
                    rakeBps = if (prizeModel.chargesEntry) properties.defaultRakeBps else 0,
                    prizeFund = fundTotal,
                    prizeFundSplit = fundAmounts.joinToString(",").takeIf { fundAmounts.isNotEmpty() },
                    prizeSplitBps = properties.defaultSplitBps,
                    // With a registered brand the kit comes from the brand,
                    // not from the client: a create request must not be able to
                    // paint somebody else's logo onto an event. Not `?:` for
                    // the accent — a brand with no colour of its own is still
                    // the brand, and the client's colour must not fill the gap.
                    sponsorId = funding?.sponsorId,
                    sponsorSlug = funding?.slug,
                    sponsorFunderUserId = funding?.funder?.id.takeIf { sponsorAmount > BigDecimal.ZERO },
                    sponsorName = funding?.name ?: dto.sponsorName?.trim()?.takeIf { it.isNotEmpty() },
                    sponsorLogoUrl = funding?.logoUrl ?: dto.sponsorLogoUrl,
                    sponsorAccent = if (funding != null) funding.accent else dto.sponsorAccent?.lowercase(),
                    sponsorAmount = sponsorAmount,
                    sponsorSplit =
                        TournamentPrizes
                            .splitByBps(sponsorAmount, splitBps)
                            .joinToString(",")
                            .takeIf { sponsorAmount > BigDecimal.ZERO },
                ),
            )

        // The organizer funds the prizes; the brand funds its own contribution.
        // Two holds under one reference, so settlement releases and charges both
        // in a single `settlePot` with no second path to keep in step.
        if (fundTotal > BigDecimal.ZERO) {
            responsibleGuard.requireStakeAllowed(organizer.id, fundTotal)

            if (!moneyService.hasMoneyOnBalance(organizer, fundTotal)) {
                throw CodedApiException(
                    HttpStatus.BAD_REQUEST,
                    ApiErrorCode.TOURNAMENT_INSUFFICIENT_FUNDS,
                    "Not enough money to fund the prize",
                )
            }

            moneyService.reserve(organizer, MoneyService.REF_TOURNAMENT, tournament.id, fundTotal)
        }

        if (funding != null && sponsorAmount > BigDecimal.ZERO) {
            // Deliberately NOT behind `responsibleGuard`. A prize contribution
            // is not a wager — the brand cannot play and cannot win — and
            // `responsible` has no notion of spending, only of staking,
            // depositing and losing. The brand's own ceilings do this job.
            if (!moneyService.hasMoneyOnBalance(funding.funder, sponsorAmount)) {
                throw CodedApiException(
                    HttpStatus.BAD_REQUEST,
                    ApiErrorCode.SPONSOR_INSUFFICIENT_FUNDS,
                    "${funding.name} does not have enough to fund the contribution",
                )
            }

            moneyService.reserve(funding.funder, MoneyService.REF_TOURNAMENT, tournament.id, sponsorAmount)
        }

        // Books the event against the campaign it names, in the same
        // transaction as the escrow it accounts for. Whatever the boost: with
        // brand money off every brand event is one at no boost, and an event
        // created from the campaign builder that never joined the campaign
        // could carry none of its event missions, nor be reported or settled
        // on (EG-605). A refusal here means the campaign moved under us
        // between the check and now, and the whole create rolls back rather
        // than leaving money held, or the brand's name, against a plan that
        // never took the event.
        val campaignId = funding?.campaignId

        if (campaignId != null && !sponsorPort.attachToCampaign(campaignId, tournament.id, sponsorAmount)) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.SPONSOR_CAMPAIGN_CHANGED,
                "That campaign can no longer take this event",
            )
        }

        // Hand the tournament to the clock that will start it. The stale sweep
        // would adopt it eventually, but "eventually" is up to five minutes and
        // an event scheduled for one minute out would miss its own start.
        guard.scheduleLifecycle(tournament.id, tournament.startsAt)

        return tournament
    }

    /**
     * Ask to be told when [tournamentId] starts, without entering it.
     *
     * Idempotent: the client renders this as a toggle, and a second POST from a
     * double tap must not race the unique constraint into a 500. A terminal
     * tournament is refused rather than silently accepted -- there is no start
     * left to be reminded of.
     */
    @IgnorableReturnValue
    @Transactional
    fun remindMe(
        user: User,
        tournamentId: String,
    ): Tournament {
        val tournament = require(tournamentId)

        if (tournament.status.isTerminal || tournament.status.isLive) {
            throw ApiException(HttpStatus.CONFLICT, "This tournament has already started")
        }

        if (tournamentReminderRepository.existsByTournamentIdAndUserId(tournamentId, user.id!!)) {
            return tournament
        }

        tournamentReminderRepository.save(TournamentReminder(tournament = tournament, user = user))

        return tournament
    }

    /** Drop the reminder. Idempotent for the same reason [remindMe] is. */
    @IgnorableReturnValue
    @Transactional
    fun forgetMe(
        user: User,
        tournamentId: String,
    ): Tournament {
        val tournament = require(tournamentId)

        tournamentReminderRepository.deleteByTournamentIdAndUserId(tournamentId, user.id!!)

        return tournament
    }

    /**
     * Registers [user]. Idempotent — a second join returns the existing seat
     * rather than escrowing a second entry fee.
     */
    @IgnorableReturnValue
    @Transactional
    fun join(
        user: User,
        tournamentId: String,
        inviteToken: String?,
    ): Tournament {
        val now = Instant.now()
        val tournament = require(tournamentId)

        tournamentPlayerRepository.findByTournamentIdAndUserId(tournamentId, user.id!!)?.let { existing ->
            if (existing.status != TournamentPlayerStatus.WITHDRAWN) return tournament

            // Re-entering after withdrawing costs nothing extra: the fee was
            // taken on the first join and never refunded once play began.
            tournamentPlayerRepository.save(
                existing.copy(status = TournamentPlayerStatus.REGISTERED, leftAt = null),
            )

            return tournament
        }

        if (!tournament.acceptsEntriesAt(now)) {
            throw ApiException(HttpStatus.CONFLICT, "Entries are closed")
        }

        if (tournament.visibility == TournamentVisibility.PRIVATE && inviteToken != tournament.inviteToken) {
            throw ApiException(HttpStatus.FORBIDDEN, "This tournament is private")
        }

        val playerCount = tournamentPlayerRepository.countByTournamentId(tournamentId)

        if (playerCount >= tournament.maxPlayers) {
            throw ApiException(HttpStatus.CONFLICT, "Tournament is full")
        }

        val entrant = tournamentEntrantResolver.resolve(tournament, user)
        val eligibility = TournamentEligibility.evaluate(tournament, entrant, joined = false, playerCount, now)

        if (!eligibility.eligible) {
            throw ApiException(HttpStatus.FORBIDDEN, "You do not meet the entry requirements")
        }

        val fee = if (tournament.prizeModel.chargesEntry) tournament.entryFee else BigDecimal.ZERO

        if (fee > BigDecimal.ZERO) {
            responsibleGuard.requireStakeAllowed(user.id, fee)
            moneyService.reserve(user, MoneyService.REF_TOURNAMENT, tournament.id, fee)
        }

        tournamentPlayerRepository.save(
            TournamentPlayer(
                tournament = tournament,
                user = user,
                seedRating = entrant.rating,
                entryPaid = fee,
                joinedAt = now,
            ),
        )

        return tournament
    }

    /**
     * Withdraws [user].
     *
     * Before the arena starts this is a full cancellation and the entry fee comes
     * back. Once it is running the seat is spent — the field was paired around
     * it — so the row survives as [TournamentPlayerStatus.WITHDRAWN] with its
     * points intact and no refund. Games already played happened.
     *
     * Under the event's row lock, taken before the player row is read, because
     * this gives money back: a cancellation refunds every entry through
     * settlement, and the two releases unserialized gave the one fee back twice
     * (EG-625).
     */
    @IgnorableReturnValue
    @Transactional
    fun leave(
        user: User,
        tournamentId: String,
    ): Tournament {
        val tournament = requireLocked(tournamentId)
        val player =
            tournamentPlayerRepository.findByTournamentIdAndUserId(tournamentId, user.id!!)
                ?: return tournament

        if (tournament.status == TournamentStatus.SCHEDULED) {
            tournamentPlayerRepository.delete(player)

            if (player.entryPaid > BigDecimal.ZERO) {
                // Only the entry fee: the same person may also hold the prize fund
                // or a brand's boost under this reference (EG-613).
                moneyService.releasePartOfReserve(user.id!!, MoneyService.REF_TOURNAMENT, tournament.id, player.entryPaid)
            }

            return tournament
        }

        if (tournament.status.isTerminal) {
            throw ApiException(HttpStatus.CONFLICT, "Tournament is over")
        }

        tournamentPlayerRepository.save(
            player.copy(status = TournamentPlayerStatus.WITHDRAWN, leftAt = Instant.now()),
        )

        return tournament
    }

    /** Steps out of the pairing pool without giving up the standing. */
    @IgnorableReturnValue
    @Transactional
    fun pause(
        user: User,
        tournamentId: String,
    ): Tournament = setPoolMembership(user, tournamentId, TournamentPlayerStatus.PAUSED)

    /** Rejoins the pairing pool. */
    @IgnorableReturnValue
    @Transactional
    fun resume(
        user: User,
        tournamentId: String,
    ): Tournament = setPoolMembership(user, tournamentId, TournamentPlayerStatus.REGISTERED)

    /**
     * Pulls a tournament that has not started and refunds every escrow under it —
     * the organizer's deposit and every entry fee alike.
     *
     * Under the event's row lock, so the refusal below is decided on the row as
     * it stands and the settlement that follows is the only one releasing the
     * field's escrow. The lock is taken here rather than left to the `save`
     * further down: nothing reads the row between them, so Hibernate is free to
     * hold that update until the transaction commits — which is long after
     * [leave] would have released the same money (EG-625).
     */
    @IgnorableReturnValue
    @Transactional
    fun cancel(
        user: User,
        tournamentId: String,
    ): Tournament {
        val tournament = requireLocked(tournamentId)

        if (tournament.organizer.id != user.id) {
            throw ApiException(HttpStatus.FORBIDDEN, "Only the organizer can cancel this tournament")
        }

        if (tournament.status != TournamentStatus.SCHEDULED) {
            throw ApiException(HttpStatus.CONFLICT, "A tournament that has started cannot be canceled")
        }

        val canceled =
            tournamentRepository.save(
                tournament.copy(status = TournamentStatus.CANCELED, canceledAt = Instant.now()),
            )

        // Through settlement rather than a bare refund, so `settled_at` is
        // stamped and a later sweep cannot refund the same escrow twice.
        settlementService.settle(tournament.id)

        guard.clearTick(tournament.id)
        guard.clearLifecycle(tournament.id)

        return canceled
    }

    private fun setPoolMembership(
        user: User,
        tournamentId: String,
        status: TournamentPlayerStatus,
    ): Tournament {
        val tournament = require(tournamentId)
        val player =
            tournamentPlayerRepository.findByTournamentIdAndUserId(tournamentId, user.id!!)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "You are not registered for this tournament")

        if (player.status == TournamentPlayerStatus.WITHDRAWN) {
            throw ApiException(HttpStatus.CONFLICT, "You have withdrawn from this tournament")
        }

        tournamentPlayerRepository.save(player.copy(status = status))

        return tournament
    }

    private fun require(tournamentId: String): Tournament =
        tournamentRepository.findById(tournamentId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "No tournament with id $tournamentId")
        }

    /** [require], with the row held for the rest of the transaction — see [TournamentRowLock]. */
    private fun requireLocked(tournamentId: String): Tournament =
        tournamentRepository.findByIdForUpdate(tournamentId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No tournament with id $tournamentId")

    /**
     * Downgrades a money model to [TournamentPrizeModel.FREE] when either switch
     * is off, rather than refusing the request. A client that reads
     * `GET /tournaments/config` hides the paid options in that configuration; a
     * stale tab that did not must not become an error page.
     */
    private fun resolvePrizeModel(requested: TournamentPrizeModel): TournamentPrizeModel =
        if (requested.hasMoney && !(properties.paidEnabled && moneyProperties.enforce)) {
            TournamentPrizeModel.FREE
        } else {
            requested
        }

    private fun validateSchedule(
        startsAt: Instant,
        dto: TournamentCreateDto,
        now: Instant,
    ) {
        if (startsAt.isBefore(now.plus(properties.minLeadTime))) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The start time is too soon")
        }

        if (startsAt.isAfter(now.plus(properties.maxLeadTime))) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The start time is too far away")
        }

        if (dto.durationMins < properties.minDurationMins || dto.durationMins > properties.maxDurationMins) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "Duration must be between ${properties.minDurationMins} and ${properties.maxDurationMins} minutes",
            )
        }

        dto.lateJoinMins?.let {
            if (it > dto.durationMins) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Late join cannot outlast the tournament")
            }
        }
    }

    private fun validateField(dto: TournamentCreateDto) {
        if (dto.maxPlayers < dto.minPlayers) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Max players cannot be below min players")
        }

        if (dto.maxPlayers > properties.maxPlayers) {
            throw ApiException(HttpStatus.BAD_REQUEST, "At most ${properties.maxPlayers} players are allowed")
        }

        val floor = dto.ratingMin
        val ceiling = dto.ratingMax

        if (floor != null && ceiling != null && floor > ceiling) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The rating range is inverted")
        }

        // The window the config publishes is the window the form draws; a
        // gate outside it came from somewhere other than the form.
        if ((floor != null && floor < properties.ratingGateMin) ||
            (ceiling != null && ceiling > properties.ratingGateMax)
        ) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "The rating gate must stay between ${properties.ratingGateMin} and ${properties.ratingGateMax}",
            )
        }

        if (dto.minReputation !in properties.reputationLevels) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "The reputation gate must be one of ${properties.reputationLevels.joinToString()}",
            )
        }
    }

    private fun validateOrganizerQuota(
        organizer: User,
        now: Instant,
    ) {
        val since = Date.from(now.minus(Duration.ofDays(1)))
        val created = tournamentRepository.countByOrganizerSince(organizer.id!!, since)

        if (created >= properties.maxPerOrganizerPerDay) {
            throw CodedApiException(
                HttpStatus.TOO_MANY_REQUESTS,
                ApiErrorCode.TOURNAMENT_DAILY_QUOTA,
                "You have created too many tournaments today",
            )
        }
    }

    /**
     * The brand this request may spend for, or null when none was named.
     *
     * A refused brand is a refused request, not a request carried on without
     * the brand: the event would go out advertising a contribution nobody was
     * charged for. The adapter behind this port is deliberately not fail-soft
     * for the same reason. The port's reason becomes the code the organizer's
     * screen branches on; the status is 403 for all of them, because whichever
     * it is, this request is not theirs to make as it stands.
     */
    private fun resolveSponsorFunding(
        organizer: User,
        dto: TournamentCreateDto,
        startsAt: Instant,
    ): SponsorFunding? {
        val sponsorId = dto.sponsorId ?: return null

        return when (
            val result =
                sponsorPort.resolveFunding(sponsorId, dto.campaignId, organizer.id!!, dto.youth, startsAt)
        ) {
            is SponsorFundingResult.Funded -> result.funding
            is SponsorFundingResult.Refused ->
                throw when (result.reason) {
                    SponsorFundingRefusal.NOT_ALLOWED ->
                        CodedApiException(
                            HttpStatus.FORBIDDEN,
                            ApiErrorCode.SPONSOR_NOT_ALLOWED,
                            "You cannot create a tournament for that brand",
                        )

                    SponsorFundingRefusal.NO_BILLING_MEMBER ->
                        CodedApiException(
                            HttpStatus.FORBIDDEN,
                            ApiErrorCode.SPONSOR_NO_BILLING_MEMBER,
                            "That brand has nobody set to be billed",
                        )

                    SponsorFundingRefusal.CAMPAIGN_NOT_LIVE ->
                        CodedApiException(
                            HttpStatus.FORBIDDEN,
                            ApiErrorCode.SPONSOR_CAMPAIGN_NOT_LIVE,
                            "That campaign is not running",
                        )

                    SponsorFundingRefusal.YOUTH_CATEGORY ->
                        CodedApiException(
                            HttpStatus.FORBIDDEN,
                            ApiErrorCode.SPONSOR_YOUTH_CATEGORY,
                            "That brand cannot sponsor a youth event: its category is not carried for all ages",
                        )

                    SponsorFundingRefusal.YOUTH_MONEY_MISSION ->
                        CodedApiException(
                            HttpStatus.FORBIDDEN,
                            ApiErrorCode.SPONSOR_YOUTH_MONEY_MISSION,
                            "That campaign pays money missions, so it cannot take a youth event",
                        )

                    SponsorFundingRefusal.EVENT_AFTER_CAMPAIGN_TERM ->
                        CodedApiException(
                            HttpStatus.FORBIDDEN,
                            ApiErrorCode.SPONSOR_EVENT_AFTER_TERM,
                            "That event starts after that campaign's term ends",
                        )
                }
        }
    }

    /**
     * What the brand is actually held for.
     *
     * Zero when money is switched off, rather than a refusal: the client hides
     * the amount in that configuration and a stale tab must not become an
     * error. The brand still appears on the event — the header, the badge and
     * the link to its page all work — it simply funds nothing.
     */
    private fun sponsorBoostFor(
        funding: SponsorFunding?,
        dto: TournamentCreateDto,
    ): BigDecimal {
        if (funding == null) {
            // A free-text sponsor name is credit-only: a thank-you, not a
            // payer. Prize money needs somebody to charge, and a string is not
            // somebody — this is also what closes the hole where any
            // authenticated caller could name an arbitrary brand and a sum.
            if (dto.sponsorAmount > BigDecimal.ZERO) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Prize money needs a registered brand")
            }

            return BigDecimal.ZERO
        }

        if (!funding.moneyAllowed) return BigDecimal.ZERO
        if (dto.sponsorAmount <= BigDecimal.ZERO) return BigDecimal.ZERO

        if (dto.sponsorAmount < funding.minBoostUsd) {
            throw CodedApiException(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.SPONSOR_BOOST_BELOW_MIN,
                "A contribution starts at ${funding.minBoostUsd}",
            )
        }

        if (dto.sponsorAmount > funding.maxBoostUsd) {
            throw CodedApiException(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.SPONSOR_BOOST_ABOVE_MAX,
                "${funding.name} cannot contribute more than ${funding.maxBoostUsd} to one event",
            )
        }

        // A campaign's remaining budget is a second ceiling, and the tighter of
        // the two wins. Checked before anything is escrowed rather than left to
        // the campaign's own refusal, so a request that cannot fit fails with a
        // sentence about the budget instead of a create that half happened.
        val remaining = funding.remainingCampaignBudget

        if (remaining != null && dto.sponsorAmount > remaining) {
            throw CodedApiException(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.SPONSOR_CAMPAIGN_BUDGET_EXCEEDED,
                "That campaign has ${remaining} left to commit",
            )
        }

        return dto.sponsorAmount.setScale(2, RoundingMode.HALF_UP)
    }

    private fun validateMoney(
        prizeModel: TournamentPrizeModel,
        dto: TournamentCreateDto,
        fundAmounts: List<BigDecimal>,
    ) {
        if (prizeModel == TournamentPrizeModel.PAID_ENTRY) {
            if (dto.entryFee < properties.minEntryFee || dto.entryFee > properties.maxEntryFee) {
                throw ApiException(
                    HttpStatus.BAD_REQUEST,
                    "The entry fee must be between ${properties.minEntryFee} and ${properties.maxEntryFee}",
                )
            }
        }

        if (prizeModel == TournamentPrizeModel.FUNDED) {
            if (fundAmounts.isEmpty()) {
                throw ApiException(HttpStatus.BAD_REQUEST, "A funded tournament needs at least one prize")
            }

            val total = fundAmounts.fold(BigDecimal.ZERO, BigDecimal::add)

            if (total > properties.maxPrizeFund) {
                throw ApiException(HttpStatus.BAD_REQUEST, "The prize fund is above the maximum")
            }
        }
    }

    /**
     * The server-owned terms of creating a tournament.
     *
     * [TournamentConfigDto.paidEnabled] is the same conjunction `create` applies,
     * so what the wizard offers and what the server will accept cannot drift.
     */
    fun config(): TournamentConfigDto =
        TournamentConfigDto(
            paidEnabled = properties.paidEnabled && moneyProperties.enforce,
            rakeBps = properties.defaultRakeBps,
            splitBps = parseSplit(properties.defaultSplitBps),
            minEntryFee = properties.minEntryFee,
            maxEntryFee = properties.maxEntryFee,
            maxPrizeFund = properties.maxPrizeFund,
            minDurationMins = properties.minDurationMins,
            maxDurationMins = properties.maxDurationMins,
            minPlayers = properties.minPlayers,
            maxPlayers = properties.maxPlayers,
            ratingMin = properties.ratingGateMin,
            ratingMax = properties.ratingGateMax,
            reputationLevels = properties.reputationLevels,
        )

    private fun parseSplit(csv: String): List<Int> =
        csv
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }

    /**
     * Slugs are random, not derived from the name: two "Friday Night Blitz"
     * events a week apart must not fight over the same `/t/{slug}` link, and a
     * name-derived slug would leak an unlisted tournament's title to anyone
     * guessing.
     */
    private fun uniqueSlug(): String {
        repeat(SLUG_ATTEMPTS) {
            val candidate = TournamentIdGenerator.generateSlug()

            if (tournamentRepository.findBySlug(candidate) == null) return candidate
        }

        return TournamentIdGenerator.generateSlug(length = 14)
    }

    private companion object {
        const val SLUG_ATTEMPTS = 5
    }
}
