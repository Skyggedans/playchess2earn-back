package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.puzzle.dto.PuzzleHubDto
import com.playchess2earn.chess.puzzle.dto.PuzzleLeaderboardDto
import com.playchess2earn.chess.puzzle.dto.PuzzleLeaderboardRowDto
import com.playchess2earn.chess.puzzle.dto.PuzzleModeDto
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionDto
import com.playchess2earn.chess.puzzle.dto.PuzzleStatsDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.springframework.cache.annotation.Cacheable
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.math.BigDecimal

/**
 * The read side of puzzles: the hub, a session snapshot, stats and the board.
 *
 * Kept apart from [PuzzleService] the way `trophy` and `referral` split theirs —
 * nothing here is transactional, and none of it may mutate a session.
 */
@Service
class PuzzleQueryService(
    private val sessionRepository: PuzzleSessionRepository,
    private val playerRepository: PuzzleSessionPlayerRepository,
    private val attemptRepository: PuzzleAttemptRepository,
    private val leaderboardRepository: PuzzleLeaderboardRepository,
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
    fun isPaidEnabled(): Boolean = properties.paidModesEnabled && moneyProperties.enforce

    /** Every mode and its terms. Public, so the landing page can show it to guests. */
    fun getModes(): List<PuzzleModeDto> {
        val isPaidEnabled = isPaidEnabled()

        return PuzzleMode.entries.map { mapper.toModeDto(it, isPaidEnabled) }
    }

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
        )
    }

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
    fun getLeaderboard(userId: Long?): PuzzleLeaderboardDto =
        PuzzleLeaderboardDto(
            top = getTopEarners(),
            you = userId?.let(::findOwnRow),
        )

    @Cacheable(value = [CACHE_LEADERBOARD], key = "'top'")
    fun getTopEarners(): List<PuzzleLeaderboardRowDto> =
        leaderboardRepository
            .findTopEarners(LEADERBOARD_DAYS, LEADERBOARD_SIZE)
            .mapIndexed { index, row ->
                PuzzleLeaderboardRowDto(
                    rank = index + 1,
                    nickname = row.nickname,
                    avatarUrl = row.avatarUrl,
                    title = null,
                    solved = row.solved,
                    earned = row.earned,
                )
            }

    /** A session snapshot for reconnecting mid-solve. */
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

    private fun findOwnRow(userId: Long): PuzzleLeaderboardRowDto? {
        val row = leaderboardRepository.findEarnerRow(LEADERBOARD_DAYS, userId) ?: return null

        return PuzzleLeaderboardRowDto(
            rank = (leaderboardRepository.countAhead(LEADERBOARD_DAYS, row.earned) + 1).toInt(),
            nickname = row.nickname,
            avatarUrl = row.avatarUrl,
            title = null,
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
        private const val CACHE_LEADERBOARD = "puzzle_leaderboard_cache"

        private const val LEADERBOARD_DAYS = 7
        private const val LEADERBOARD_SIZE = 5
    }
}
