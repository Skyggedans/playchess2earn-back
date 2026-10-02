package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.PROVISIONAL_RD
import com.playchess2earn.chess.game.dto.ProfileExtremesDto
import com.playchess2earn.chess.game.dto.ProfileGamesDto
import com.playchess2earn.chess.game.dto.ProfileResultsDto
import com.playchess2earn.chess.game.dto.ProfileStatGameDto
import com.playchess2earn.chess.game.dto.ProfileStatsDto
import com.playchess2earn.chess.rating.RatingQueryService
import com.playchess2earn.chess.rating.dto.UserRatingDto
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * Two games belong to the same sitting when fewer than this passed between
 * them.
 *
 * The number is a judgement, not a fact, which is exactly why it is named once
 * here: "max session" and "games in a row" both mean nothing until somebody
 * says where one session ends, and a second copy of that decision elsewhere
 * would quietly answer differently.
 */
private const val SESSION_GAP_MS = 30L * 60 * 1000

/** How many games each of the two named lists holds. */
private const val NAMED_GAMES = 3

/**
 * The profile's detailed statistics panel.
 *
 * Everything is computed from the rounds themselves on read (EG-490). There is no stored
 * aggregate to fall out of date, and no nightly job to trust: the panel is what
 * the history says, every time it is opened.
 *
 * The sequence half — streaks, games in a row, sessions — is folded in Kotlin
 * over the already-ordered seats rather than in SQL. Window functions can do it,
 * but three passes of `max(...) over (partition by ...)` to recover something a
 * single walk states plainly is a trade nobody reading this later would thank us
 * for.
 */
@Service
class ProfileStatsService(
    private val profileStatsRepository: ProfileStatsRepository,
    private val ratingQueryService: RatingQueryService,
) {
    @Transactional(readOnly = true)
    fun statsFor(userId: Long, variant: GameVariant?, speed: Speed?): ProfileStatsDto {
        val seats = profileStatsRepository
            .findSeats(userId, GameStatus.FINISHED)
            .filter { it.matches(variant, speed) }
            .map { it.forPlayer() }

        val category = categoryFor(userId, variant, speed)

        return ProfileStatsDto(
            rating = category?.rating,
            deviation = category?.rd,
            isProvisional = category != null && category.rd > PROVISIONAL_RD,
            progressionLast12 = progressionFor(userId, category),
            games = gamesOf(seats),
            results = resultsOf(userId, seats),
            extremes = extremesOf(userId, seats, category),
            bestVictories = named(seats, isBest = true),
            worstDefeats = named(seats, isBest = false),
        )
    }

    /**
     * Which rating category the header speaks for.
     *
     * With no mode asked for, the most-played one — the same choice `User.rating`
     * makes for the headline figure, so the two never disagree on the profile.
     */
    private fun categoryFor(userId: Long, variant: GameVariant?, speed: Speed?): UserRatingDto? {
        val ratings = ratingQueryService.getRatings(userId)

        if (variant != null && speed != null) {
            return ratings.firstOrNull { it.variant == variant && it.speed == speed }
        }

        return ratings.filter { it.gamesCount > 0 }.maxByOrNull { it.gamesCount }
    }

    private fun progressionFor(userId: Long, category: UserRatingDto?): Int? {
        if (category == null) return null

        val history = ratingQueryService.getHistory(userId, category.variant, category.speed)

        if (history.size < 2) return null

        return history.last().rating - history[maxOf(0, history.size - 12)].rating
    }

    /**
     * Every finished round is a game (EG-490). Time played is the game's own
     * engaged time, which already spans all its rounds — so once per game.
     */
    private fun gamesOf(seats: List<PlayerSeat>) = ProfileGamesDto(
        total = seats.size,
        rated = seats.count { it.isStaked && !it.isTournament },
        tournament = seats.count { it.isTournament },
        casual = seats.count { !it.isStaked && !it.isTournament },
        timePlayedMs = seats.distinctBy { it.gameId }.sumOf { it.durationMs },
    )

    private fun resultsOf(userId: Long, seats: List<PlayerSeat>) = ProfileResultsDto(
        wins = seats.count { it.outcome == Outcome.WIN },
        draws = seats.count { it.outcome == Outcome.DRAW },
        losses = seats.count { it.outcome == Outcome.LOSS },
        disconnects = seats.count { it.isDisconnect },
        averageOpponentRating = ratingQueryService.averageOpponentRating(
            userId,
            seats.map { it.gameId }.distinct(),
        ),
    )

    private fun extremesOf(
        userId: Long,
        seats: List<PlayerSeat>,
        category: UserRatingDto?,
    ): ProfileExtremesDto {
        val wins = streaks(seats) { it.outcome == Outcome.WIN }
        val losses = streaks(seats) { it.outcome == Outcome.LOSS }
        val sessions = sessions(seats)

        val history = category
            ?.let { ratingQueryService.getHistory(userId, it.variant, it.speed) }
            .orEmpty()

        return ProfileExtremesDto(
            highestRating = category?.peak,
            highestRatingAt = history.firstOrNull { it.rating == category?.peak }?.createdAt,
            lowestRating = category?.lowest,
            lowestRatingAt = history.firstOrNull { it.rating == category?.lowest }?.createdAt,
            bestWinStreak = wins.best,
            currentWinStreak = wins.current,
            bestLossStreak = losses.best,
            currentLossStreak = losses.current,
            bestGamesInARow = sessions.maxOfOrNull { it.games } ?: 0,
            currentGamesInARow = sessions.lastOrNull()?.games ?: 0,
            longestSessionMs = sessions.maxOfOrNull { it.spanMs },
            averageSessionMs = if (sessions.isEmpty()) {
                null
            } else {
                sessions.sumOf { it.spanMs } / sessions.size
            },
        )
    }

    /**
     * The longest run of games matching [predicate], and the run still open at
     * the end of the history.
     */
    private fun streaks(seats: List<PlayerSeat>, predicate: (PlayerSeat) -> Boolean): Streak {
        var best = 0
        var current = 0

        seats.forEach { seat ->
            current = if (predicate(seat)) current + 1 else 0
            best = maxOf(best, current)
        }

        return Streak(best = best, current = current)
    }

    /** Consecutive games less than [SESSION_GAP_MS] apart. Seats arrive ordered. */
    private fun sessions(seats: List<PlayerSeat>): List<Session> {
        val sessions = mutableListOf<Session>()

        seats.forEach { seat ->
            val open = sessions.lastOrNull()

            if (open != null && seat.playedAtMs - open.endedAtMs < SESSION_GAP_MS) {
                sessions[sessions.lastIndex] = open.copy(
                    endedAtMs = seat.playedAtMs,
                    games = open.games + 1,
                )
            } else {
                sessions += Session(
                    startedAtMs = seat.playedAtMs,
                    endedAtMs = seat.playedAtMs,
                    games = 1,
                )
            }
        }

        return sessions
    }

    /**
     * The three biggest rating gains, or the three biggest losses.
     *
     * Only games that moved the rating qualify: a casual win over a stronger
     * player is a good memory, but it is not a "best rated victory". Nor does
     * an annulled round (EG-445): it is nobody's victory or defeat.
     */
    private fun named(seats: List<PlayerSeat>, isBest: Boolean): List<ProfileStatGameDto> {
        val moved =
            seats
                .filter { it.outcome != Outcome.ANNULLED }
                .filter { if (isBest) it.ratingDelta > 0 else it.ratingDelta < 0 }

        val ordered = if (isBest) {
            moved.sortedByDescending { it.ratingDelta }
        } else {
            moved.sortedBy { it.ratingDelta }
        }

        return ordered.take(NAMED_GAMES).map { seat ->
            ProfileStatGameDto(
                gameId = seat.gameId,
                opponentNickname = seat.opponentNickname,
                ratingDelta = seat.ratingDelta,
                playedAt = seat.playedAtMs,
            )
        }
    }
}

private data class Streak(val best: Int, val current: Int)

private data class Session(val startedAtMs: Long, val endedAtMs: Long, val games: Int) {
    val spanMs: Long get() = endedAtMs - startedAtMs
}

/** [ANNULLED]: played, but a fair-play verdict made it nobody's result (EG-445). */
private enum class Outcome { WIN, DRAW, LOSS, ANNULLED }

/** One finished round expressed entirely from the viewed player's side. */
private data class PlayerSeat(
    val gameId: String,
    val playedAtMs: Long,
    val outcome: Outcome,
    val isDisconnect: Boolean,
    val isStaked: Boolean,
    val isTournament: Boolean,
    val durationMs: Long,
    val ratingDelta: Int,
    val opponentNickname: String?,
)

private fun ProfileStatsSeat.matches(variant: GameVariant?, speed: Speed?): Boolean {
    if (variant == null || speed == null) return true

    return this.variant == variant &&
        SpeedClassifier.classify(timeLimit, timeBase, timeIncrement) == speed
}

private fun ProfileStatsSeat.forPlayer(): PlayerSeat {
    val outcome =
        when {
            annulled -> Outcome.ANNULLED
            winnerSide == null -> Outcome.DRAW
            winnerSide == side -> Outcome.WIN
            else -> Outcome.LOSS
        }

    return PlayerSeat(
        gameId = gameId,
        playedAtMs = playedAt.time,
        outcome = outcome,
        // FORFEIT is a decisive result like any other; it is a disconnection
        // only for the side it was settled against.
        isDisconnect = status == GameStatus.FORFEIT && outcome == Outcome.LOSS,
        isStaked = bet > BigDecimal.ZERO,
        isTournament = type == GameType.TOURNAMENT,
        durationMs = durationMs ?: 0,
        ratingDelta = ratingDelta ?: 0,
        opponentNickname = opponentNickname,
    )
}
