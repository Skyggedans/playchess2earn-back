package com.playchess2earn.chess.game

import org.slf4j.LoggerFactory
import org.springframework.cache.CacheManager
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * Takes a round out of the series score and the head-to-head record, and puts
 * it back (EG-445).
 *
 * A round won by a player a fair-play verdict found guilty counts nowhere; if
 * the verdict is overturned on appeal, it counts again. Money and rating are
 * not this class's: a verdict refunds the victim and restores their rating
 * through `FairPlayRefundService`. Free and staked games alike — a free game's
 * score is as public as a staked one's.
 *
 * The mark is the id of the case that set it (`game_rounds.annulled_by_case_id`),
 * so an overturn lifts exactly its own. After either, the game's cached frame
 * goes and a fresh one is published once the verdict commits: the game may be
 * over, and no other save would ever bring the score up to date.
 *
 * Either holds the game's row from before it reads a round until the verdict
 * commits, and recounts the score from the rounds in SQL (EG-549). A round
 * decided before the lock was granted is in the recount; a command that read
 * the game earlier waits for the verdict and writes no score of its own -- the
 * counters are not updatable through `Game`. This is the verdict's last lock:
 * the refund before it restores a rating under the player's row lock, which a
 * game's own settlement also takes before its save locks the game's row.
 */
@Service
class RoundAnnulmentService(
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val cacheManager: CacheManager,
    @param:Lazy private val gameService: GameService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Annuls round [roundNumber] of [gameId] for case [caseId] when
     * [accusedNickname] won it, by that round's own seats. False — and
     * nothing changed — when the round has no result to take (a draw, a void,
     * one not over), the accused did not win it, or another case already did.
     */
    @IgnorableReturnValue
    @Transactional
    fun annulWonBy(
        caseId: Long,
        gameId: String,
        roundNumber: Int,
        accusedNickname: String,
    ): Boolean {
        if (gameRepository.lockRow(gameId) == null) return false

        val round = gameRoundRepository.findByGameIdAndNumber(gameId, roundNumber) ?: return false

        if (round.annulledByCaseId != null) return false
        if (round.status !in GameStatus.FINISHED) return false

        val winner = round.winnerSide ?: return false

        if (round.seats.nicknameOf(winner) != accusedNickname) return false

        // The mark alone, and only onto a round no case has marked (EG-519):
        // saved whole, the round read above went back as it was read, over the
        // seats a rematch had given it since; and of two verdicts crossing,
        // both passed the check above and the later mark won. The loaded round
        // is told too, for whatever reads it later in this transaction — the
        // column is not updatable through the entity, so that writes nothing.
        if (gameRoundRepository.markAnnulled(caseId, gameId, roundNumber) == 0) return false

        round.annulledByCaseId = caseId

        log.info("Fair-play case {} takes round {} of game {} out of the score", caseId, roundNumber, gameId)

        rescore(gameId)

        return true
    }

    /** Puts back every round [caseId] took out — its verdict was overturned on appeal — and says which. */
    @Transactional
    fun restoreAnnulledBy(caseId: Long): List<GameRoundId> {
        val rounds = gameRoundRepository.findAllByAnnulledByCaseId(caseId)

        if (rounds.isEmpty()) return emptyList()

        val restored = rounds.map { GameRoundId(it.game.id, it.number) }
        val gameIds = restored.map { it.gameId }.distinct().sorted()

        // The games' rows first, in id order, as a verdict takes its one.
        gameIds.forEach { gameRepository.lockRow(it) }

        // As the mark went in, by a targeted update, and the loaded rounds
        // told: a verdict still standing on one of them reads it next, to put
        // its own mark back.
        val _ = gameRoundRepository.liftAnnulment(caseId)

        rounds.forEach { it.annulledByCaseId = null }

        gameIds.forEach { gameId ->
            log.info("Fair-play case {} overturned: its rounds of game {} count again", caseId, gameId)

            rescore(gameId)
        }

        return restored
    }

    /**
     * Recounts the series score of [gameId], whose row the caller holds, from
     * its rounds onto the seats it has now, drops its cached frame, and
     * republishes once the verdict has committed.
     */
    private fun rescore(gameId: String) {
        gameRepository.recountSeriesScore(gameId, GameStatus.FINISHED)
        cacheManager.getCache(CACHE_GAMES)?.evict(gameId)

        afterCommit { gameService.publishGameState(gameId) }
    }

    private fun afterCommit(action: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action()

            return
        }

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = action()
            },
        )
    }

    private companion object {
        const val CACHE_GAMES = "games_cache"
    }
}
