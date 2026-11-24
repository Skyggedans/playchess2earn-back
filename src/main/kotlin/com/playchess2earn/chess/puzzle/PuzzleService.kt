package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.fairplay.FairPlayConsentService
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.puzzle.dto.PuzzleHintResultDto
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveDto
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveResultDto
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionCreateDto
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionDto
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import kotlin.math.abs

/**
 * The write side of puzzles: starting a session, taking a move, handing out a
 * hint, and ending the session.
 *
 * The integrity rules all live here, and they share one idea — **the client's
 * whole vocabulary is `(sessionId, ordinal, ply, uci)`**. It cannot assert a
 * score, an outcome or a payout, because none of those are inputs. Concretely:
 *
 * - the solution never leaves the server ([PuzzleValidator] is the only reader);
 * - a submit asserts `result == PENDING` *and* the caller's ply against the
 *   attempt row, so a replay or a double-submit finds an already-advanced ply;
 * - an illegal move is a 400, not a miss — the board that rendered it already
 *   proved legality, so an illegal submission means a tampered client;
 * - timing is server-side from [PuzzleAttempt.servedAt] and the session
 *   deadline; a client-reported elapsed time is logged, never scored.
 */
@Service
class PuzzleService(
    private val sessionRepository: PuzzleSessionRepository,
    private val playerRepository: PuzzleSessionPlayerRepository,
    private val attemptRepository: PuzzleAttemptRepository,
    private val selector: PuzzleSelector,
    private val validator: PuzzleValidator,
    private val ratingService: PuzzleRatingService,
    private val statsService: PuzzleStatsService,
    private val settlementService: PuzzleSettlementService,
    private val queueService: PuzzleQueueService,
    private val broadcaster: PuzzleBroadcaster,
    private val guard: PuzzleGuard,
    private val moneyService: MoneyService,
    private val responsibleGuard: ResponsibleGuard,
    private val accountLockProvider: AccountLockProvider,
    private val mapper: PuzzleMapper,
    private val properties: PuzzleProperties,
    private val moneyProperties: MoneyProperties,
    private val transformPicker: PuzzleTransformPicker,
    private val consentService: FairPlayConsentService,
) {
    /**
     * Opens today's free puzzle. Unstaked, one puzzle, no clock — the warm-up
     * that keeps a streak alive.
     */
    @Transactional
    fun startFree(user: User): PuzzleSessionDto {
        val userId = requireUserId(user)
        val session =
            sessionRepository.save(
                PuzzleSession(
                    mode = PuzzleMode.FREE,
                    status = PuzzleSessionStatus.RUNNING,
                    stake = BigDecimal.ZERO,
                    seats = 1,
                    startedAt = Instant.now(),
                ),
            )

        val player = playerRepository.save(PuzzleSessionPlayer(session = session, user = user))
        val attempt =
            serveNext(session, player, userId, ordinal = 0)
                ?: throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "No puzzles available")

        statsService.markFreeTaken(user)

        return mapper.toSessionDto(session, listOf(player), user, attempt)
    }

    /**
     * Opens a staked session.
     *
     * Order matters: refuse the mode, then the stake, then the account, then the
     * concurrency claim, and only then take the money. Every check that can
     * reject the request happens before a single cent moves, so a rejection
     * never leaves an orphaned escrow.
     */
    @Transactional
    fun startSession(
        user: User,
        dto: PuzzleSessionCreateDto,
    ): PuzzleSessionDto {
        val userId = requireUserId(user)
        val terms = requirePlayableMode(dto.mode)

        requireFairPlayConsent(dto.mode, userId)
        requireStake(terms, dto.stake)
        requireUnlocked(user)
        responsibleGuard.requireStakeAllowed(user.id, dto.stake)

        if (!moneyService.hasMoneyOnBalance(user, dto.stake)) {
            throw ApiException(HttpStatus.PAYMENT_REQUIRED, "Not enough balance")
        }

        // Duel, race and tournament fill seats before they start, so they go
        // through matchmaking instead of opening a session outright.
        if (dto.mode.isMatched) {
            return startMatched(user, userId, dto, terms)
        }

        val now = Instant.now()
        val deadline = terms.durationSecs?.let { now.plusSeconds(it.toLong()) }

        val session =
            sessionRepository.save(
                PuzzleSession(
                    mode = dto.mode,
                    status = PuzzleSessionStatus.RUNNING,
                    stake = dto.stake,
                    rakeBps = terms.rakeBps,
                    // The terms are copied onto the row at start, so changing
                    // configuration later cannot alter what a running session pays.
                    pot = potFor(dto.mode, terms, dto.stake),
                    seats = terms.seats,
                    durationSecs = terms.durationSecs,
                    targetSolves = terms.targetSolves,
                    multiplierBps = terms.multiplierBps,
                    startedAt = now,
                    deadlineAt = deadline,
                ),
            )

        guard.claimActiveSession(userId, session.id)
        moneyService.reserve(user, MoneyService.REF_PUZZLE_SESSION, session.id, dto.stake)

        val player = playerRepository.save(PuzzleSessionPlayer(session = session, user = user))
        val attempt = serveNext(session, player, userId, ordinal = 0)

        if (attempt == null) {
            // Nothing to play means nothing to charge for; the caller only sees the 503.
            val _ = moneyService.cancelReserve(MoneyService.REF_PUZZLE_SESSION, session.id)
            guard.releaseActiveSession(userId)

            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "No puzzles available")
        }

        deadline?.let { guard.scheduleDeadline(session.id, it) }

        return mapper.toSessionDto(session, listOf(player), user, attempt)
    }

    /**
     * Seats the caller at a table, opening one if there is none to join.
     *
     * The whole decision runs under the queue lock, so two nodes cannot sell the
     * same last seat. The caller stakes either way — a table waiting for a field
     * is holding real escrow, which is exactly why the queue holds sessions
     * rather than loose players.
     */
    private fun startMatched(
        user: User,
        userId: Long,
        dto: PuzzleSessionCreateDto,
        terms: PuzzleModeProperties,
    ): PuzzleSessionDto {
        val rating = ratingService.ratingOf(userId)

        val seated =
            queueService.withOpenTable(dto.mode, dto.stake, rating, properties.ratingBand, dto.tableId) { open ->
                val joinable =
                    open
                        ?.sessionId
                        ?.let { sessionRepository.findById(it).orElse(null) }
                        ?.takeIf { it.status == PuzzleSessionStatus.MATCHING }
                        // Never seat somebody opposite themselves, however many tabs
                        // they opened.
                        ?.takeIf { playerRepository.findBySessionIdAndUserId(it.id, userId) == null }

                if (joinable == null) {
                    // A tap on a live card is binding. Opening a fresh table
                    // here would escrow the player alone at a table nobody
                    // else is sitting at, believing they had joined somebody;
                    // the refusal sends the client back to re-read the strip.
                    if (dto.tableId != null) {
                        throw ApiException(HttpStatus.CONFLICT, "That table is no longer open")
                    }

                    val opened = openTable(user, userId, dto, terms)

                    PuzzleSeatOutcome(value = opened.first, openedSessionId = opened.second.id)
                } else {
                    val (view, isFull) = joinTable(user, userId, joinable, terms)

                    PuzzleSeatOutcome(
                        value = view,
                        claimedSessionId = if (isFull) joinable.id else null,
                        openedSessionId = if (isFull) null else joinable.id,
                    )
                }
            }

        return seated ?: throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Matchmaking is busy, try again")
    }

    private fun openTable(
        user: User,
        userId: Long,
        dto: PuzzleSessionCreateDto,
        terms: PuzzleModeProperties,
    ): Pair<PuzzleSessionDto, PuzzleSession> {
        val session =
            sessionRepository.save(
                PuzzleSession(
                    mode = dto.mode,
                    status = PuzzleSessionStatus.MATCHING,
                    stake = dto.stake,
                    rakeBps = terms.rakeBps,
                    pot = potFor(dto.mode, terms, dto.stake),
                    seats = terms.seats,
                    durationSecs = terms.durationSecs,
                    targetSolves = terms.targetSolves,
                    multiplierBps = terms.multiplierBps,
                ),
            )

        guard.claimActiveSession(userId, session.id)
        moneyService.reserve(user, MoneyService.REF_PUZZLE_SESSION, session.id, dto.stake)

        val player = playerRepository.save(PuzzleSessionPlayer(session = session, user = user, seat = 0))

        broadcaster.publishToUser(userId, session, listOf(player))

        return mapper.toSessionDto(session, listOf(player), user, current = null) to session
    }

    /** Adds a seat, and starts the session when that was the last one. */
    private fun joinTable(
        user: User,
        userId: Long,
        session: PuzzleSession,
        terms: PuzzleModeProperties,
    ): Pair<PuzzleSessionDto, Boolean> {
        // Taking a seat at somebody else's staked table is the same stake.
        responsibleGuard.requireStakeAllowed(userId, session.stake)
        guard.claimActiveSession(userId, session.id)
        moneyService.reserve(user, MoneyService.REF_PUZZLE_SESSION, session.id, session.stake)

        val taken = playerRepository.countBySessionId(session.id)

        playerRepository.save(PuzzleSessionPlayer(session = session, user = user, seat = taken))

        val players = playerRepository.findBySessionId(session.id)

        if (players.size < terms.seats) {
            broadcaster.publishSession(session, players)

            return mapper.toSessionDto(session, players, user, current = null) to false
        }

        val started = beginMatchedSession(session, players, terms)

        return mapper.toSessionDto(
            started,
            playerRepository.findBySessionId(session.id),
            user,
            current =
                playerRepository
                    .findBySessionIdAndUserId(session.id, userId)
                    ?.id
                    ?.let { attemptRepository.findByPlayerIdAndOrdinal(it, 0) },
        ) to true
    }

    /**
     * Starts a full table on one shared puzzle.
     *
     * The same position for everybody is the whole point of a duel, and it must
     * be new to all of them — a player who has solved it before would win on
     * recall rather than on tactics.
     *
     * Play begins a few seconds in the future so both clients run the same
     * countdown off the same server stamp. A move before then is refused, which
     * is why the countdown needs no separate state or timer.
     */
    private fun beginMatchedSession(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
        terms: PuzzleModeProperties,
    ): PuzzleSession {
        val userIds = players.mapNotNull { it.user.id }
        val rating = userIds.map(ratingService::ratingOf).average().toInt()
        val puzzle =
            selector.pickShared(userIds, rating)
                ?: throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "No puzzles available")

        val startsAt = Instant.now().plusSeconds(COUNTDOWN_SECONDS)
        val deadline =
            terms.durationSecs
                ?.let { startsAt.plusSeconds(it.toLong()) }
                ?: startsAt.plusSeconds(DUEL_WINDOW_SECONDS)

        val started =
            sessionRepository.save(
                session.copy(
                    status = PuzzleSessionStatus.RUNNING,
                    startedAt = startsAt,
                    deadlineAt = deadline,
                ),
            )

        players.forEach { player ->
            attemptRepository.save(
                PuzzleAttempt(
                    player = player,
                    puzzle = puzzle,
                    user = player.user,
                    ordinal = 0,
                    servedAt = startsAt,
                    // Each seat gets its own frame: the same problem, so the
                    // duel stays fair, under a FEN nobody can look up.
                    transform = transformPicker.pick(session.mode, puzzle.fen),
                ),
            )

            player.user.id?.let { selector.markServed(it, puzzle, startsAt.toEpochMilli()) }
        }

        guard.scheduleDeadline(session.id, deadline)

        val seated = playerRepository.findBySessionId(session.id)

        broadcaster.publishSession(started, seated)
        userIds.forEach { broadcaster.publishToUser(it, started, seated) }

        return started
    }

    /**
     * Takes the money and stops, once the target is reached.
     *
     * Refused below the target: cashing out early would turn a bet against a
     * target into a bet with no downside.
     */
    @Transactional
    fun cashOut(
        user: User,
        sessionId: String,
    ): PuzzleSessionDto {
        val userId = requireUserId(user)
        val session = loadSession(sessionId)

        // One player cashing out would close and settle the whole field
        // (EG-781); a tournament player stops through [finish] instead.
        if (session.mode == PuzzleMode.TOURNAMENT) {
            throw ApiException(HttpStatus.CONFLICT, "A tournament cannot be cashed out; finish your own run instead")
        }

        val player = participantOrThrow(sessionId, userId)

        if (session.status != PuzzleSessionStatus.RUNNING) {
            throw ApiException(HttpStatus.CONFLICT, "Session is not running")
        }

        val target = session.targetSolves

        if (target != null && player.solved < target) {
            throw ApiException(HttpStatus.CONFLICT, "Target not reached yet")
        }

        finishAndSettle(session, player)

        return reload(session.id, user)
    }

    /**
     * Ends the caller's own run in a tournament while the rest of the field
     * plays on (EG-778): their score is frozen where it stands, and every move
     * and hint from them is refused from here on.
     *
     * The session itself closes and settles only once nobody is left playing,
     * or when its clock runs out — one player stopping must never end the
     * tournament for the others, which is what [cashOut] would do. Idempotent:
     * a repeat finish, or one after the session has closed, changes nothing.
     *
     * The caller's escrow and their one-live-session claim stay with the
     * session until it settles; settlement pays them by their frozen score.
     */
    @Transactional
    fun finish(
        user: User,
        sessionId: String,
    ): PuzzleSessionDto {
        val userId = requireUserId(user)
        val session = loadSession(sessionId)

        if (session.mode != PuzzleMode.TOURNAMENT) {
            throw ApiException(HttpStatus.CONFLICT, "Only a tournament can be finished early")
        }

        // Before the participant read, so a move racing this finish has
        // either landed already or reads the finished row after it.
        sessionRepository.lockSeat(sessionId, userId)

        val player = participantOrThrow(sessionId, userId)

        if (player.finishedAt != null) return reload(sessionId, user)

        if (session.status != PuzzleSessionStatus.RUNNING) {
            throw ApiException(HttpStatus.CONFLICT, "Session is not running")
        }

        val now = Instant.now()

        if (isPastDeadline(session, now)) {
            // Time is up for everybody, so there is nobody left to wait for.
            expire(sessionId)

            return reload(sessionId, user)
        }

        sessionRepository.lockFieldFinish(sessionId)
        playerRepository.save(player.copy(finishedAt = now))

        // The current puzzle stays PENDING, so the frozen board still shows
        // it; the closing sweep times it out with everybody else's.
        if (playerRepository.countBySessionIdAndFinishedAtIsNull(sessionId) == 0L) {
            expire(sessionId)
        } else {
            publishScoreboard(session)
        }

        return reload(sessionId, user)
    }

    /** Expires a session whose clock has run out. Called by the sweeper. */
    @Transactional
    fun expire(sessionId: String) {
        val session = sessionRepository.findById(sessionId).orElse(null) ?: return

        if (!session.status.isLive) {
            // Adopt an orphan rather than just forgetting it. A session that
            // reached a terminal status without settling is escrow nobody owns,
            // and this sweeper is the only thing that would ever look at it
            // again. Settling twice is a no-op, so this is safe to run on every
            // already-settled session it sweeps past.
            if (session.settledAt == null) {
                settlementService.settle(sessionId)
                playerRepository.findBySessionId(sessionId).forEach {
                    it.user.id?.let(guard::releaseActiveSession)
                }
            }

            guard.clearDeadline(sessionId)

            return
        }

        val players = playerRepository.findBySessionId(sessionId)
        val now = Instant.now()

        players.forEach { player ->
            player.id
                ?.let(attemptRepository::findByPlayerIdOrderByOrdinalAsc)
                ?.lastOrNull { it.result == PuzzleAttemptResult.PENDING }
                ?.let { attemptRepository.save(it.copy(result = PuzzleAttemptResult.TIMED_OUT, settledAt = now)) }

            playerRepository.save(player.copy(finishedAt = player.finishedAt ?: now))
        }

        sessionRepository.save(
            session.copy(status = PuzzleSessionStatus.FINISHED, finishedAt = now),
        )

        settlementService.settle(sessionId)
        broadcaster.publishSession(loadSession(sessionId), playerRepository.findBySessionId(sessionId))

        guard.clearDeadline(sessionId)
        players.forEach { it.user.id?.let(guard::releaseActiveSession) }
    }

    /**
     * Abandons a session that never filled its seats. The escrow always comes
     * back — `game`'s stale-abandon path leaks it, and that gap must not be
     * copied here.
     */
    @Transactional
    fun abandon(
        sessionId: String,
        status: PuzzleSessionStatus,
    ) {
        val session = sessionRepository.findById(sessionId).orElse(null) ?: return

        if (!session.status.isLive) return

        if (session.status == PuzzleSessionStatus.MATCHING) {
            queueService.withdraw(session.mode, session.stake, session.id)
        }

        sessionRepository.save(session.copy(status = status, finishedAt = Instant.now()))
        settlementService.settle(sessionId)

        guard.clearDeadline(sessionId)
        playerRepository.findBySessionId(sessionId).forEach {
            it.user.id?.let(guard::releaseActiveSession)
        }
    }

    /**
     * Takes one solver move.
     *
     * Every early return here is a guard rather than a scoring branch — by the
     * time a move is actually validated, the session is running, in time, and the
     * attempt is the one the caller thinks it is.
     */
    @Transactional
    fun move(
        user: User,
        sessionId: String,
        dto: PuzzleMoveDto,
    ): PuzzleMoveResultDto {
        val userId = requireUserId(user)
        val session = loadSession(sessionId)

        lockSeatIfFinishable(session, userId)

        val player = participantOrThrow(sessionId, userId)

        if (session.status != PuzzleSessionStatus.RUNNING) {
            throw ApiException(HttpStatus.CONFLICT, "Session is not running")
        }

        requireStillPlaying(player)
        guard.requireSubmitAllowance(sessionId, userId)

        val now = Instant.now()
        val startsAt = session.startedAt

        if (startsAt != null && now.isBefore(startsAt)) {
            // The countdown is still running. Both clients render it off this
            // same stamp, so an early move means a client that jumped the gun.
            throw ApiException(HttpStatus.TOO_EARLY, "The session has not started yet")
        }

        if (isPastDeadline(session, now)) {
            return timeOut(session, player, user, now)
        }

        val served =
            attemptRepository.findByPlayerIdAndOrdinal(requireId(player.id), dto.ordinal)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such puzzle in this session")

        if (served.result != PuzzleAttemptResult.PENDING) {
            throw ApiException(HttpStatus.CONFLICT, "This puzzle is already finished")
        }

        if (served.ply != dto.ply) {
            // A resent or replayed request: the server has already moved past
            // this ply, so accepting it would score the same move twice.
            throw ApiException(HttpStatus.CONFLICT, "Stale move")
        }

        // Summed in before the verdict, so a wrong move keeps its evidence too.
        val attempt = logClockDrift(served.observed(dto.telemetry), dto, now)

        // In the attempt's own frame (EG-817): the client was served the
        // disguised position, so the line it is checked against is disguised too.
        val verdict = validator.validate(attempt.servedFen, attempt.servedSolution, attempt.ply, dto.uci)

        return when (verdict) {
            is PuzzleMoveVerdict.Wrong -> onWrongMove(session, player, user, attempt, now)
            is PuzzleMoveVerdict.Correct -> onCorrectMove(session, player, user, attempt, verdict, now)
        }
    }

    /**
     * Reveals the from-square of the next solver move — never the destination,
     * and never the rest of the line.
     *
     * Free, by design: charging a losing player mid-session is an in-play upsell,
     * and it would move money outside the session's escrow. The hint is paid for
     * in score instead, and a hinted attempt earns no rating at all.
     */
    @Transactional
    fun hint(
        user: User,
        sessionId: String,
        ordinal: Int,
    ): PuzzleHintResultDto {
        val userId = requireUserId(user)
        val session = loadSession(sessionId)

        if (session.status != PuzzleSessionStatus.RUNNING) {
            throw ApiException(HttpStatus.CONFLICT, "Session is not running")
        }

        lockSeatIfFinishable(session, userId)

        val player = participantOrThrow(sessionId, userId)

        requireStillPlaying(player)

        val attempt =
            attemptRepository.findByPlayerIdAndOrdinal(requireId(player.id), ordinal)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such puzzle in this session")

        if (attempt.result != PuzzleAttemptResult.PENDING) {
            throw ApiException(HttpStatus.CONFLICT, "This puzzle is already finished")
        }

        if (!attempt.hintUsed) {
            attemptRepository.save(attempt.copy(hintUsed = true))
            playerRepository.save(player.copy(hintsUsed = player.hintsUsed + 1))
        }

        return PuzzleHintResultDto(
            fromSquare = validator.hintSquare(attempt.servedSolution, attempt.ply),
            pointsFactorBps = properties.hintPointsFactor,
        )
    }

    /** Ends a session the caller walked away from. */
    @Transactional
    fun leave(
        user: User,
        sessionId: String,
    ): PuzzleSessionDto {
        val userId = requireUserId(user)
        val session = loadSession(sessionId)

        // Walking out of a running tournament ends the leaver's run alone
        // (EG-781): their score freezes and the field plays on, settling when
        // the last player has finished or the clock runs out.
        if (session.mode == PuzzleMode.TOURNAMENT && session.status == PuzzleSessionStatus.RUNNING) {
            return finish(user, sessionId)
        }

        val player = participantOrThrow(sessionId, userId)
        val now = Instant.now()

        // A tournament player who finished early is waiting on the field, not
        // walking out of it: leaving then must not abandon everybody else's
        // session. Their result arrives when the field settles.
        if (session.mode == PuzzleMode.TOURNAMENT && player.finishedAt != null && session.status.isLive) {
            return reload(session.id, user)
        }

        // A table that never filled is withdrawn rather than left for the
        // sweeper: the next arrival must not be seated at a session whose only
        // player has gone.
        if (session.status == PuzzleSessionStatus.MATCHING) {
            queueService.withdraw(session.mode, session.stake, session.id)
        }

        playerRepository.save(player.copy(finishedAt = now))

        val status =
            if (session.status == PuzzleSessionStatus.MATCHING) {
                PuzzleSessionStatus.CANCELED
            } else {
                PuzzleSessionStatus.ABANDONED
            }

        sessionRepository.save(session.copy(status = status, finishedAt = now))
        settlementService.settle(session.id)

        guard.clearDeadline(session.id)
        guard.releaseActiveSession(userId)

        return reload(session.id, user)
    }

    private fun onCorrectMove(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
        user: User,
        attempt: PuzzleAttempt,
        verdict: PuzzleMoveVerdict.Correct,
        now: Instant,
    ): PuzzleMoveResultDto {
        if (!verdict.isSolved) {
            // Mid-line: the server has applied the solver's move and the scripted
            // reply, and hands back the position it computed itself.
            val advanced = attemptRepository.save(attempt.copy(ply = attempt.ply + 2))

            return mapper.toMoveResult(
                isCorrect = true,
                attempt = advanced,
                player = player,
                fen = verdict.fen,
                replyUci = verdict.replyUci,
                next = null,
                session = null,
            )
        }

        val points = pointsFor(attempt, player)
        val solvedAttempt =
            attemptRepository.save(
                attempt.copy(
                    ply = attempt.ply + 1,
                    result = PuzzleAttemptResult.SOLVED,
                    points = points,
                    settledAt = now,
                    elapsedMs = elapsedMillis(attempt, now),
                ),
            )

        val scored =
            playerRepository.save(
                player.copy(
                    score = player.score + points,
                    solved = player.solved + 1,
                    combo = player.combo + 1,
                ),
            )

        statsService.recordAttempt(user, isSolved = true)
        ratingService.applyAttempt(user, attempt.puzzle, solvedAttempt, session.id)
        publishScoreboard(session)

        return finishOrContinue(session, scored, user, solvedAttempt, verdict.fen, verdict.replyUci, isCorrect = true)
    }

    private fun onWrongMove(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
        user: User,
        attempt: PuzzleAttempt,
        now: Instant,
    ): PuzzleMoveResultDto {
        val isRetryable = !session.mode.isPaid
        val wrong = attempt.copy(wrongMoves = attempt.wrongMoves + 1)

        // Free play forgives a wrong move so a beginner can keep working at the
        // position; a staked attempt is single-strike, which is also what stops a
        // player brute-forcing every legal move for the pot.
        val updatedAttempt =
            attemptRepository.save(
                if (isRetryable) {
                    wrong
                } else {
                    wrong.copy(result = PuzzleAttemptResult.FAILED, settledAt = now, elapsedMs = elapsedMillis(attempt, now))
                },
            )

        val updatedPlayer =
            playerRepository.save(
                player.copy(
                    combo = 0,
                    misses = if (isRetryable) player.misses else player.misses + 1,
                ),
            )

        if (isRetryable) {
            return mapper.toMoveResult(
                isCorrect = false,
                attempt = updatedAttempt,
                player = updatedPlayer,
                fen = null,
                replyUci = null,
                next = null,
                session = null,
            )
        }

        statsService.recordAttempt(user, isSolved = false)
        ratingService.applyAttempt(user, attempt.puzzle, updatedAttempt, session.id)
        publishScoreboard(session)

        return finishOrContinue(session, updatedPlayer, user, updatedAttempt, null, null, isCorrect = false)
    }

    /**
     * After a puzzle ends: either serve the next one or close the session.
     *
     * Free mode is a single puzzle, so it always closes here. Timed modes keep
     * going until the clock, the target or the miss limit says otherwise.
     */
    private fun finishOrContinue(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
        user: User,
        attempt: PuzzleAttempt,
        fen: String?,
        replyUci: String?,
        isCorrect: Boolean,
    ): PuzzleMoveResultDto {
        val userId = requireUserId(user)
        val maxMisses = properties.modeOrNull(session.mode)?.maxMisses
        val isOutOfLives = maxMisses != null && player.misses >= maxMisses

        // First correct solution takes the duel, decided by the server's own
        // ordering rather than by whose message arrived first.
        val isDuelDecided =
            session.mode == PuzzleMode.DUEL &&
                (isCorrect || attempt.result == PuzzleAttemptResult.FAILED)

        if (session.mode == PuzzleMode.FREE || isOutOfLives || isDuelDecided) {
            finishAndSettle(session, player)

            return mapper.toMoveResult(
                isCorrect = isCorrect,
                attempt = attempt,
                player = playerRepository.findBySessionIdAndUserId(session.id, userId) ?: player,
                fen = fen,
                replyUci = replyUci,
                next = null,
                session = reload(session.id, user),
            )
        }

        val next = serveNext(session, player, userId, ordinal = attempt.ordinal + 1)

        return mapper.toMoveResult(
            isCorrect = isCorrect,
            attempt = attempt,
            player = player,
            fen = fen,
            replyUci = replyUci,
            next = next?.let { mapper.toServeDto(it, session) },
            session = null,
        )
    }

    private fun timeOut(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
        user: User,
        now: Instant,
    ): PuzzleMoveResultDto {
        val pending =
            attemptRepository
                .findByPlayerIdOrderByOrdinalAsc(requireId(player.id))
                .lastOrNull { it.result == PuzzleAttemptResult.PENDING }

        val timedOut =
            pending?.let {
                attemptRepository.save(it.copy(result = PuzzleAttemptResult.TIMED_OUT, settledAt = now))
            }

        // Settle here rather than only marking the session finished. The
        // deadline sweeper cannot rescue it — `expire` returns early on any
        // non-live status — so a session parked FINISHED-but-unsettled would
        // strand the player's escrow and their one-live-session claim forever.
        finishAndSettle(session, player)

        return mapper.toMoveResult(
            isCorrect = false,
            attempt = timedOut,
            player = playerRepository.findBySessionIdAndUserId(session.id, requireUserId(user)) ?: player,
            fen = null,
            replyUci = null,
            next = null,
            session = reload(session.id, user),
        )
    }

    /** Draws and records the next puzzle, or null when the bank is exhausted. */
    private fun serveNext(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
        userId: Long,
        ordinal: Int,
    ): PuzzleAttempt? {
        val rating = ratingService.ratingOf(userId)
        val puzzle =
            sharedPuzzleAt(session, ordinal)
                ?: selector.pick(userId, rating, count = 1).firstOrNull()
                ?: return null
        val servedAt = Instant.now()

        val attempt =
            attemptRepository.save(
                PuzzleAttempt(
                    player = player,
                    puzzle = puzzle,
                    user = player.user,
                    ordinal = ordinal,
                    servedAt = servedAt,
                    transform = transformPicker.pick(session.mode, puzzle.fen),
                ),
            )

        selector.markServed(userId, puzzle, servedAt.toEpochMilli())

        return attempt
    }

    /**
     * The puzzle this session has already committed to at [ordinal].
     *
     * Solo modes have nothing to share, so they draw fresh every time. A matched
     * field inherits whatever the first player to reach the position was given —
     * otherwise a "race" would be several people solving different problems.
     */
    private fun sharedPuzzleAt(
        session: PuzzleSession,
        ordinal: Int,
    ): Puzzle? {
        if (!session.mode.isMatched) return null

        return attemptRepository.findSharedPuzzle(session.id, ordinal).firstOrNull()
    }

    /**
     * Base points times the combo multiplier, halved when a hint was taken.
     * Computed here rather than trusted from the client — this is the number the
     * pot is eventually split by.
     */
    private fun pointsFor(
        attempt: PuzzleAttempt,
        player: PuzzleSessionPlayer,
    ): Int {
        val multiplier = 1 + minOf(player.combo, properties.maxComboBonus)
        val full = properties.basePoints * multiplier

        return if (attempt.hintUsed) full * properties.hintPointsFactor / 10000 else full
    }

    private fun isPastDeadline(
        session: PuzzleSession,
        now: Instant,
    ): Boolean {
        val deadline = session.deadlineAt ?: return false

        // Network jitter must not cost a player the puzzle they solved in time.
        return now.isAfter(deadline.plus(properties.grace))
    }

    private fun elapsedMillis(
        attempt: PuzzleAttempt,
        now: Instant,
    ): Long = now.toEpochMilli() - attempt.servedAt.toEpochMilli()

    /**
     * The client's own stopwatch is telemetry. A large divergence from the
     * server's delta is a cheap tamper signal worth a log line, and the widest
     * one is kept on the attempt for the fair-play score — never scored alone.
     */
    private fun logClockDrift(
        attempt: PuzzleAttempt,
        dto: PuzzleMoveDto,
        now: Instant,
    ): PuzzleAttempt {
        val reported = dto.clientElapsedMs ?: return attempt
        val actual = elapsedMillis(attempt, now)
        val drift = abs(actual - reported)

        if (drift > CLOCK_DRIFT_LOG_THRESHOLD_MS) {
            log.warn(
                "Puzzle clock drift on attempt {}: client reported {}ms, server measured {}ms",
                attempt.id,
                reported,
                actual,
            )
        }

        // Kept as well as logged (EG-818): the widest gap is fair-play evidence.
        return attempt.copy(clockDriftMs = maxOf(attempt.clockDriftMs ?: 0L, drift))
    }

    /**
     * Closes a session and hands it to settlement.
     *
     * Marking finished and paying out are one step on purpose: a session that is
     * over but unsettled is escrow nobody owns, and the sweeper would only find
     * it on its next tick.
     */
    private fun finishAndSettle(
        session: PuzzleSession,
        player: PuzzleSessionPlayer,
    ) {
        val now = Instant.now()

        sessionRepository.save(session.copy(status = PuzzleSessionStatus.FINISHED, finishedAt = now))
        playerRepository.save(player.copy(finishedAt = player.finishedAt ?: now))

        settlementService.settle(session.id)

        guard.clearDeadline(session.id)
        player.user.id?.let(guard::releaseActiveSession)
    }

    /**
     * Pushes the shared scoreboard, for the modes that have one to share.
     *
     * A solo session has nobody to tell, so it stays entirely on the REST
     * response.
     */
    private fun publishScoreboard(session: PuzzleSession) {
        if (!session.mode.isMatched) return

        broadcaster.publishSession(session, playerRepository.findBySessionId(session.id))
    }

    /** The session as the caller should now see it, straight from the database. */
    private fun reload(
        sessionId: String,
        user: User,
    ): PuzzleSessionDto {
        val session = loadSession(sessionId)
        val players = playerRepository.findBySessionId(sessionId)

        return mapper.toSessionDto(session, players, user, current = null)
    }

    /**
     * The mode's terms, or a refusal.
     *
     * A staked mode needs the product switch AND money enforcement: with
     * enforcement off every reserve and settle is a no-op, so accepting a stake
     * would take an entry fee that never existed and promise a payout that never
     * arrives.
     */
    private fun requirePlayableMode(mode: PuzzleMode): PuzzleModeProperties {
        val terms =
            properties.modeOrNull(mode)
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "Unknown mode")

        if (mode.isPaid && !(properties.paidModesEnabled && moneyProperties.enforce)) {
            throw ApiException(HttpStatus.CONFLICT, "This mode is not available yet")
        }

        return terms
    }

    /**
     * Paid modes open only behind the current proctoring consent (EG-825),
     * refused before anything is reserved or queued. The free daily puzzle
     * never asks: consent gates paid play, not the platform.
     */
    private fun requireFairPlayConsent(
        mode: PuzzleMode,
        userId: Long,
    ) {
        if (mode.isPaid && !consentService.hasProctoringConsent(userId)) {
            throw ApiException(HttpStatus.FORBIDDEN, "Fair-play consent required")
        }
    }

    /** Only the published stakes are accepted — never an amount the client picked. */
    private fun requireStake(
        terms: PuzzleModeProperties,
        stake: BigDecimal,
    ) {
        if (terms.stakes.none { it.compareTo(stake) == 0 }) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Unsupported stake")
        }
    }

    /**
     * A locked account may not put money in. Deliberately not applied to leaving
     * or cancelling: a locked player must always be able to exit and recover
     * their escrow, which is the same call `lobby` makes.
     */
    private fun requireUnlocked(user: User) {
        val userId = user.id ?: return

        if (accountLockProvider.lockFor(userId) != null) {
            throw ApiException(HttpStatus.LOCKED, "Your account is locked")
        }
    }

    /** The gross prize before rake, recorded on the session at start. */
    private fun potFor(
        mode: PuzzleMode,
        terms: PuzzleModeProperties,
        stake: BigDecimal,
    ): BigDecimal =
        when (mode) {
            PuzzleMode.FREE -> {
                BigDecimal.ZERO
            }

            PuzzleMode.RUSH -> {
                stake
                    .multiply(BigDecimal(terms.multiplierBps ?: 0))
                    .divide(BigDecimal(10000), 2, RoundingMode.DOWN)
            }

            else -> {
                stake.multiply(BigDecimal(terms.seats))
            }
        }

    /**
     * Takes [PuzzleSessionRepository.lockSeat] where a player can finish
     * before the session does — a tournament, and only a tournament, so every
     * other mode's move path is exactly as it was.
     */
    private fun lockSeatIfFinishable(
        session: PuzzleSession,
        userId: Long,
    ) {
        if (session.mode == PuzzleMode.TOURNAMENT) {
            sessionRepository.lockSeat(session.id, userId)
        }
    }

    private fun requireStillPlaying(player: PuzzleSessionPlayer) {
        if (player.finishedAt != null) {
            throw ApiException(HttpStatus.CONFLICT, "You have already finished this session")
        }
    }

    private fun loadSession(sessionId: String): PuzzleSession =
        sessionRepository.findById(sessionId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "No such session")
        }

    private fun participantOrThrow(
        sessionId: String,
        userId: Long,
    ): PuzzleSessionPlayer =
        playerRepository.findBySessionIdAndUserId(sessionId, userId)
            ?: throw ApiException(HttpStatus.FORBIDDEN, "Not a participant of this session")

    private fun requireUserId(user: User): Long = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Unknown user")

    private fun requireId(id: Long?): Long = id ?: throw ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Unsaved entity")

    companion object {
        private val log = LoggerFactory.getLogger(PuzzleService::class.java)

        private const val CLOCK_DRIFT_LOG_THRESHOLD_MS = 5000L

        /** How long both clients get to run the same "3, 2, 1" before play. */
        private const val COUNTDOWN_SECONDS = 3L

        /**
         * A duel has no published duration, but an unbounded one would hold two
         * stakes open forever if both players walked away.
         */
        private const val DUEL_WINDOW_SECONDS = 180L
    }
}
