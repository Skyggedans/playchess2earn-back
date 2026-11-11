package com.playchess2earn.chess.tournament

import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Turns a finished game into points on the board.
 *
 * Runs synchronously inside the transaction that saved the game result, not off
 * an async listener. Scoring has to be atomic with the result: the pairing tick
 * fires every second, and a player whose points and streak flag are not yet
 * written would be re-paired and then scored at the wrong multiplier on the
 * very next game.
 *
 * Idempotent on [TournamentPairing.finishedAt]. `game` saves terminal states
 * more than once — a rematch round on an already-finished game runs the same
 * path again — so the second call has to be a no-op rather than a second
 * helping of points.
 */
@Service
class TournamentResultService(
    private val playerRepository: TournamentPlayerRepository,
    private val pairingRepository: TournamentPairingRepository,
    private val tournamentRepository: TournamentRepository,
    private val guard: TournamentGuard,
    private val broadcaster: TournamentBroadcaster,
    @param:Lazy private val queryService: TournamentQueryService,
) {
    /**
     * Records the outcome of the game behind [gameId].
     *
     * [winnerUserId] null with [isVoid] false is a draw; [isVoid] is a game that
     * produced no result the arena can score — aborted, or still open when the
     * finish grace ran out. A void scores zero for both and is deliberately not
     * a draw, which pays a point each.
     */
    @Transactional
    fun record(
        gameId: String,
        winnerUserId: Long?,
        isVoid: Boolean,
        absentUserId: Long? = null,
    ) {
        val pairing = pairingRepository.findByGameId(gameId) ?: return

        if (pairing.finishedAt != null) return

        val tournamentId = pairing.tournament.id
        val white = playerRepository.findByTournamentIdAndUserId(tournamentId, pairing.whiteUserId)
        val black = playerRepository.findByTournamentIdAndUserId(tournamentId, pairing.blackUserId)

        if (white == null || black == null) {
            log.warn("Tournament pairing {} has a player who is no longer registered", gameId)

            return
        }

        val scoreWhite =
            when {
                isVoid -> null
                winnerUserId == null -> 0.5
                winnerUserId == pairing.whiteUserId -> 1.0
                winnerUserId == pairing.blackUserId -> 0.0
                else -> null
            }

        val result =
            when {
                scoreWhite == null -> TournamentPairingResult.VOID
                scoreWhite > 0.5 -> TournamentPairingResult.WHITE
                scoreWhite < 0.5 -> TournamentPairingResult.BLACK
                else -> TournamentPairingResult.DRAW
            }

        // Read both ranks BEFORE either award lands: once white is saved, black's
        // rank has already moved, and the delta would be measured against a board
        // that is half updated.
        val whiteRankBefore = rankOf(tournamentId, white)
        val blackRankBefore = rankOf(tournamentId, black)

        val whiteApplied =
            apply(white, black, scoreWhite ?: 0.0, isVoid = scoreWhite == null, isWhite = true, rankBefore = whiteRankBefore)
        val blackApplied =
            apply(black, white, 1.0 - (scoreWhite ?: 1.0), isVoid = scoreWhite == null, isWhite = false, rankBefore = blackRankBefore)

        val whiteAward = whiteApplied.award
        val blackAward = blackApplied.award

        // A player who did not come to the board is taken out of the pool
        // (GR-ROUND-12). Left in it they were paired again within the second
        // and forfeited again, for as long as the arena ran: 17 of 18 games of
        // a ten-minute arena of two (EG-727). Their points stay; `resume` puts
        // them back.
        listOf(whiteApplied.player, blackApplied.player)
            .filter { it.user.id == absentUserId && it.status == TournamentPlayerStatus.REGISTERED }
            .forEach { playerRepository.save(it.copy(status = TournamentPlayerStatus.PAUSED)) }

        pairingRepository.save(
            pairing.copy(
                whitePoints = whiteAward.points,
                blackPoints = blackAward.points,
                whiteOnFire = whiteAward.wasOnFire,
                blackOnFire = blackAward.wasOnFire,
                winnerUserId = winnerUserId.takeIf { scoreWhite != null && scoreWhite != 0.5 },
                result = result,
                finishedAt = Instant.now(),
            ),
        )

        // Both players are free again, so bring the next tick forward rather
        // than making them wait out the current one.
        tournamentRepository.findById(tournamentId).ifPresent {
            if (it.status == TournamentStatus.RUNNING) {
                guard.scheduleTick(tournamentId, Instant.now())
            }
        }

        queryService.publishSnapshot(tournamentId)

        // Both new ranks are read after both awards have landed. Reading white's
        // between the two would measure it against a board that is half updated,
        // which is the same reason the pre-game ranks are read together above.
        //
        // A void moved nothing, so there is nothing to announce.
        if (scoreWhite != null) {
            publishRanks(tournamentId, whiteApplied, blackApplied)
        }
    }

    /**
     * Tells each player where they now stand.
     *
     * The kind was declared on the wire from the beginning and never sent, so
     * the viewer's own row sat still until they reloaded the page.
     */
    private fun publishRanks(
        tournamentId: String,
        white: Applied,
        black: Applied,
    ) {
        listOf(white, black).forEach {
            broadcaster.publishRank(
                userId = it.player.user.id ?: return@forEach,
                tournamentId = tournamentId,
                rank = rankOf(tournamentId, it.player),
                // The player's total, not the award for this game — `apply`
                // computes the sum on the way to saving it and used to throw it
                // away.
                points = it.player.points,
                isOnFire = it.award.onFire,
            )
        }
    }

    /**
     * Applies one side's award.
     *
     * A void leaves the streak alone: the player did not fail to win, they were
     * never given the chance, and breaking a run over an aborted board would
     * punish them for someone else's disconnect.
     */
    private fun apply(
        player: TournamentPlayer,
        opponent: TournamentPlayer,
        score: Double,
        isVoid: Boolean,
        isWhite: Boolean,
        rankBefore: Int,
    ): Applied {
        if (isVoid) {
            return Applied(
                award =
                    TournamentAward(
                        points = 0,
                        wasOnFire = player.onFire,
                        streakWins = player.streakWins,
                        onFire = player.onFire,
                    ),
                player = player,
            )
        }

        val award = TournamentScoring.award(score, player.streakWins, player.onFire)

        val saved =
            playerRepository.save(
                player.copy(
                points = player.points + award.points,
                gamesPlayed = player.gamesPlayed + 1,
                wins = player.wins + if (score >= 1.0) 1 else 0,
                draws = player.draws + if (score > 0.0 && score < 1.0) 1 else 0,
                losses = player.losses + if (score <= 0.0) 1 else 0,
                streakWins = award.streakWins,
                onFire = award.onFire,
                previousRank = rankBefore,
                whiteCount = player.whiteCount + if (isWhite) 1 else 0,
                opponentRatingSum = player.opponentRatingSum + opponent.seedRating,
                    performanceSum =
                        player.performanceSum +
                            TournamentScoring.performanceDelta(opponent.seedRating, score),
                ),
            )

        return Applied(award = award, player = saved)
    }

    /**
     * One side's award and the row it was written into.
     *
     * The award alone is not enough to tell a player anything: its `points` is
     * what this one game paid, while what they want beside their rank is the
     * total the save has just produced.
     */
    private data class Applied(
        val award: TournamentAward,
        val player: TournamentPlayer,
    )

    /** Where [player] stands right now, on the same ordering the standings use. */
    private fun rankOf(
        tournamentId: String,
        player: TournamentPlayer,
    ): Int =
        playerRepository
            .rankOf(
                tournamentId = tournamentId,
                points = player.points,
                performanceSum = player.performanceSum,
                seedRating = player.seedRating,
                playerId = player.id ?: 0L,
            ).toInt()

    private companion object {
        val log = LoggerFactory.getLogger(TournamentResultService::class.java)
    }
}
