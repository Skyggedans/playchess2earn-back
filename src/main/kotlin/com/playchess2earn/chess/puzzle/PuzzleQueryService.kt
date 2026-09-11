package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.puzzle.dto.PuzzleDemoDto
import com.playchess2earn.chess.puzzle.dto.PuzzleHubDto
import com.playchess2earn.chess.puzzle.dto.PuzzleLeaderboardDto
import com.playchess2earn.chess.puzzle.dto.PuzzleLeaderboardRowDto
import com.playchess2earn.chess.puzzle.dto.PuzzleModeDto
import com.playchess2earn.chess.puzzle.dto.PuzzleOpenSeatDto
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionDto
import com.playchess2earn.chess.puzzle.dto.PuzzleStatsDto
import com.playchess2earn.chess.shared.config.RedisConfig
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import com.playchess2earn.chess.user.User
import org.springframework.cache.annotation.Cacheable
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * The read side of puzzles: the hub, a session snapshot, stats and the board.
 *
 * Kept apart from [PuzzleService] the way `trophy` and `referral` split theirs —
 * none of it may mutate a session.
 *
 * Every public method is `@Transactional(readOnly = true)`, and that is load
 * bearing rather than decorative. `spring.jpa.open-in-view` is **false**, so a
 * Hibernate session exists only inside a transaction, while every association in
 * this module is `@ManyToOne(fetch = LAZY)`. A read method without a transaction
 * therefore throws `LazyInitializationException` — a 500 — the instant it
 * touches `player.user.nickname` or `attempt.puzzle.fen`. `getSession` shipped
 * without one and failed on the first request a client made.
 *
 * `readOnly` on top of that keeps Hibernate from flushing state these paths only
 * ever meant to look at. `PuzzleTransactionBoundaryTest` holds the rule.
 */
@Service
class PuzzleQueryService(
    private val sessionRepository: PuzzleSessionRepository,
    private val playerRepository: PuzzleSessionPlayerRepository,
    private val attemptRepository: PuzzleAttemptRepository,
    private val leaderboardRepository: PuzzleLeaderboardRepository,
    private val leaderboardCache: PuzzleLeaderboardCache,
    private val popularityCache: PuzzlePopularityCache,
    private val puzzleRepository: PuzzleRepository,
    private val queueService: PuzzleQueueService,
    private val broadcaster: PuzzleBroadcaster,
    private val ratingService: PuzzleRatingService,
    private val statsService: PuzzleStatsService,
    private val mapper: PuzzleMapper,
    private val properties: PuzzleProperties,
    private val moneyProperties: MoneyProperties,
) {
    /**
     * Whether staked modes may be entered at all.
     *
     * Both switches must be on: `puzzle.paid-modes-enabled` is the product's, and
     * `money.enforce` is the platform's. With enforcement off, `MoneyService`
     * makes every reserve and settle a no-op — offering a staked mode then would
     * put "escrowed stake · instant payout" on screen over nothing happening.
     */
    @Transactional(readOnly = true)
    fun isPaidEnabled(): Boolean = properties.paidModesEnabled && moneyProperties.enforce

    /** Every mode and its terms. Public, so the landing page can show it to guests. */
    @Transactional(readOnly = true)
    fun getModes(): List<PuzzleModeDto> {
        val isPaidEnabled = isPaidEnabled()
        val popular = popularityCache.popularModes()

        return PuzzleMode.entries.map { mapper.toModeDto(it, isPaidEnabled, popular) }
    }

    @Transactional(readOnly = true)
    fun getHub(user: User): PuzzleHubDto {
        val userId = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Unknown user")
        val stats = getStats(user)

        return PuzzleHubDto(
            rating = stats.rating,
            dayStreak = stats.dayStreak,
            earned7d = leaderboardRepository.sumEarned(LEADERBOARD_DAYS, userId),
            isFreeAvailable = statsService.isFreeAvailable(userId),
            modes = getModes(),
            stats = stats,
            leaderboard = getLeaderboard(userId),
            resumableSessionId = findResumable(userId),
            openSeats = getOpenSeats(),
        )
    }

    @Transactional(readOnly = true)
    fun getStats(user: User): PuzzleStatsDto {
        val userId = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Unknown user")
        val stats = statsService.findOrNull(userId)

        return PuzzleStatsDto(
            rating = ratingService.ratingOf(userId),
            solved = stats?.solvedCount ?: 0,
            winRatePercent = stats?.winRatePercent ?: 0,
            dayStreak = stats?.dayStreak ?: 0,
            bestStreak = stats?.bestStreak ?: 0,
            netEarned = stats?.netEarned ?: BigDecimal.ZERO,
        )
    }

    /**
     * The board, plus the caller's own row even when they are outside the top.
     *
     * The top slice is cached for everyone; the caller's row is not, because it
     * is per-user and cheap.
     */
    @Transactional(readOnly = true)
    fun getLeaderboard(userId: Long?): PuzzleLeaderboardDto =
        PuzzleLeaderboardDto(
            top = leaderboardCache.getTopEarners(),
            you = userId?.let(::findOwnRow),
        )

    /** A session snapshot for reconnecting mid-solve. */
    @Transactional(readOnly = true)
    fun getSession(
        user: User,
        sessionId: String,
    ): PuzzleSessionDto {
        val userId = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Unknown user")

        val session =
            sessionRepository.findById(sessionId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "No such session")
            }

        val players = playerRepository.findBySessionId(sessionId)

        // Only participants may read a session: the snapshot carries the current
        // position, and handing that to a bystander would let them pre-solve a
        // puzzle their opponent is still working on.
        val you =
            players.firstOrNull { it.user.id == userId }
                ?: throw ApiException(HttpStatus.FORBIDDEN, "Not a participant of this session")

        val current =
            you.id
                ?.let { attemptRepository.findByPlayerIdOrderByOrdinalAsc(it) }
                ?.lastOrNull { it.result == PuzzleAttemptResult.PENDING }

        return mapper.toSessionDto(session, players, user, current)
    }

    /**
     * Re-publishes a session's scoreboard, for a client that has just
     * subscribed. Carries no position, so it is safe to push to the whole topic.
     */
    @Transactional(readOnly = true)
    fun publishSessionSnapshot(sessionId: String) {
        val session = sessionRepository.findById(sessionId).orElse(null) ?: return

        broadcaster.publishSession(session, playerRepository.findBySessionId(sessionId))
    }

    /**
     * Tables waiting for a field right now, per mode and stake — the "live now"
     * strip.
     *
     * Real open seats, not the mockup's fabricated feed: a page that takes
     * deposits must not invent activity.
     */
    @Transactional(readOnly = true)
    fun getOpenSeats(): List<PuzzleOpenSeatDto> {
        if (!isPaidEnabled()) return emptyList()

        return PuzzleMode.entries
            .filter { it.isMatched }
            .flatMap { mode ->
                val terms = properties.modeOrNull(mode) ?: return@flatMap emptyList()

                terms.stakes.mapNotNull { stake ->
                    val open = queueService.openSeatCount(mode, stake)

                    if (open == 0L) return@mapNotNull null

                    PuzzleOpenSeatDto(
                        mode = mode,
                        stake = stake,
                        pot = stake.multiply(java.math.BigDecimal(terms.seats)),
                        seats = terms.seats,
                        seatsTaken = 1,
                        openTables = open,
                    )
                }
            }
    }

    /**
     * One easy puzzle for the landing page, solution included.
     *
     * Safe precisely because it is separate: this bypasses sessions, rating and
     * money entirely, so handing over the answer costs nothing. Cached, since
     * every anonymous visitor hits it and none of them need a different one.
     *
     * `unless` matters: the cache manager is built with
     * `disableCachingNullValues`, so caching a null throws and turns an empty
     * bank into a 500 on a public endpoint rather than an honest 404.
     */
    @Cacheable(value = [CACHE_DEMO], key = "'demo'", unless = "#result == null")
    @Transactional(readOnly = true)
    fun getDemoPuzzle(): PuzzleDemoDto? {
        val puzzle =
            puzzleRepository
                .findCandidates(DEMO_MIN_RATING, DEMO_MAX_RATING, 0.0, 1)
                .firstOrNull()
                ?: return null

        return PuzzleDemoDto(
            fen = puzzle.fen,
            sideToMove = if (puzzle.fen.split(' ').getOrNull(1) == "b") "black" else "white",
            solutionUci = puzzle.solution,
            rating = puzzle.rating,
            theme = puzzle.primaryTheme,
        )
    }

    private fun findOwnRow(userId: Long): PuzzleLeaderboardRowDto? {
        val row = leaderboardRepository.findEarnerRow(LEADERBOARD_DAYS, userId) ?: return null

        return PuzzleLeaderboardRowDto(
            rank = (leaderboardRepository.countAhead(LEADERBOARD_DAYS, row.earned) + 1).toInt(),
            nickname = row.nickname,
            avatarUrl = row.avatarUrl,
            // The same resolver the cached top slice uses: the viewer's own row
            // and their entry in the top five must agree about the badge.
            title = playerTitleLabel(row.title, row.rating),
            solved = row.solved,
            earned = row.earned,
        )
    }

    private fun findResumable(userId: Long): String? =
        sessionRepository
            .findByParticipant(userId, listOf(PuzzleSessionStatus.RUNNING, PuzzleSessionStatus.COUNTDOWN))
            .firstOrNull()
            ?.id

    companion object {
        private const val CACHE_DEMO = RedisConfig.CACHE_PUZZLE_DEMO

        /** Easy enough that a visitor solves it, hard enough to be a tactic. */
        private const val DEMO_MIN_RATING = 600
        private const val DEMO_MAX_RATING = 1100

        private const val LEADERBOARD_DAYS = PuzzleLeaderboardCache.LEADERBOARD_DAYS
    }
}
