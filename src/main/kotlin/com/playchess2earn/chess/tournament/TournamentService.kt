package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.shared.exception.ApiException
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
    private val tournamentEntrantResolver: TournamentEntrantResolver,
    private val moneyService: MoneyService,
    private val responsibleGuard: ResponsibleGuard,
    private val moneyProperties: MoneyProperties,
    private val properties: TournamentProperties,
    private val guard: TournamentGuard,
    private val settlementService: TournamentSettlementService,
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

        val prizeModel = resolvePrizeModel(dto.prizeModel)
        val fundAmounts = dto.prizeFund.filter { it > BigDecimal.ZERO }

        validateMoney(prizeModel, dto, fundAmounts)

        val fundTotal =
            if (prizeModel == TournamentPrizeModel.FUNDED) {
                fundAmounts.fold(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP)
            } else {
                BigDecimal.ZERO
            }
        val sponsorAmount = dto.sponsorAmount.takeIf { dto.sponsorName != null } ?: BigDecimal.ZERO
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
                    prizeModel = prizeModel,
                    entryFee = if (prizeModel.chargesEntry) dto.entryFee else BigDecimal.ZERO,
                    rakeBps = if (prizeModel.chargesEntry) properties.defaultRakeBps else 0,
                    prizeFund = fundTotal,
                    prizeFundSplit = fundAmounts.joinToString(",").takeIf { fundAmounts.isNotEmpty() },
                    prizeSplitBps = properties.defaultSplitBps,
                    sponsorName = dto.sponsorName?.trim()?.takeIf { it.isNotEmpty() },
                    sponsorLogoUrl = dto.sponsorLogoUrl,
                    sponsorAccent = dto.sponsorAccent,
                    sponsorAmount = sponsorAmount,
                    sponsorSplit =
                        TournamentPrizes
                            .splitByBps(sponsorAmount, splitBps)
                            .joinToString(",")
                            .takeIf { sponsorAmount > BigDecimal.ZERO },
                ),
            )

        val deposit = fundTotal.add(sponsorAmount)

        if (deposit > BigDecimal.ZERO) {
            responsibleGuard.requireStakeAllowed(organizer.id, deposit)

            if (!moneyService.hasMoneyOnBalance(organizer, deposit)) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money to fund the prize")
            }

            moneyService.reserve(organizer, MoneyService.REF_TOURNAMENT, tournament.id, deposit)
        }

        // Hand the tournament to the clock that will start it. The stale sweep
        // would adopt it eventually, but "eventually" is up to five minutes and
        // an event scheduled for one minute out would miss its own start.
        guard.scheduleLifecycle(tournament.id, tournament.startsAt)

        return tournament
    }

    /**
     * Registers [user]. Idempotent — a second join returns the existing seat
     * rather than escrowing a second entry fee.
     */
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
     */
    @Transactional
    fun leave(
        user: User,
        tournamentId: String,
    ): Tournament {
        val tournament = require(tournamentId)
        val player =
            tournamentPlayerRepository.findByTournamentIdAndUserId(tournamentId, user.id!!)
                ?: return tournament

        if (tournament.status == TournamentStatus.SCHEDULED) {
            tournamentPlayerRepository.delete(player)

            if (player.entryPaid > BigDecimal.ZERO) {
                moneyService.cancelReserve(user.id!!, MoneyService.REF_TOURNAMENT, tournament.id)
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
    @Transactional
    fun pause(
        user: User,
        tournamentId: String,
    ): Tournament = setPoolMembership(user, tournamentId, TournamentPlayerStatus.PAUSED)

    /** Rejoins the pairing pool. */
    @Transactional
    fun resume(
        user: User,
        tournamentId: String,
    ): Tournament = setPoolMembership(user, tournamentId, TournamentPlayerStatus.REGISTERED)

    /**
     * Pulls a tournament that has not started and refunds every escrow under it —
     * the organizer's deposit and every entry fee alike.
     */
    @Transactional
    fun cancel(
        user: User,
        tournamentId: String,
    ): Tournament {
        val tournament = require(tournamentId)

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

    /**
     * Downgrades a money model to [TournamentPrizeModel.FREE] when either switch
     * is off, rather than refusing the request. The client already hides the paid
     * options in that configuration; a stale tab must not become an error page.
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
    }

    private fun validateOrganizerQuota(
        organizer: User,
        now: Instant,
    ) {
        val since = Date.from(now.minus(Duration.ofDays(1)))
        val created = tournamentRepository.countByOrganizerSince(organizer.id!!, since)

        if (created >= properties.maxPerOrganizerPerDay) {
            throw ApiException(HttpStatus.TOO_MANY_REQUESTS, "You have created too many tournaments today")
        }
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
