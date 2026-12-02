package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * "Who wins?" — the crowd's call on each live board of an arena (EG-870).
 *
 * An opinion and nothing more: no stake, no reward, no effect on the game. One
 * call per account per board, the first one standing; the split is public and
 * pushed to everyone on the arena's page after each counted call. The two
 * people at a board may not call it.
 */
@Service
class TournamentBoardVoteService(
    private val pairingRepository: TournamentPairingRepository,
    private val voteRepository: TournamentBoardVoteRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * Counts [userId]'s [pick] on the board playing [gameId], and answers that
     * board's split with the call that stands — the first one, if this was a
     * second.
     */
    @Transactional
    fun vote(
        userId: Long,
        tournamentId: String,
        gameId: String,
        pick: TournamentBoardVotePick,
    ): TournamentBoardVoteDto {
        val pairing =
            pairingRepository.findByGameId(gameId)?.takeIf { it.tournament.id == tournamentId }
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Board not found")

        if (pairing.finishedAt != null) {
            throw ApiException(HttpStatus.CONFLICT, "This board has finished")
        }

        if (pairing.opponentOf(userId) != null) {
            throw ApiException(HttpStatus.FORBIDDEN, "Players cannot vote on their own board")
        }

        val inserted = voteRepository.castVote(tournamentId, gameId, userId, pick.name)
        val result = tallies(listOf(gameId), userId).single()

        if (inserted > 0) {
            eventPublisher.publishEvent(
                StompSendEvent(
                    String.format(TOPIC_VOTES, tournamentId),
                    TournamentBoardVoteStompDto(result.gameId, result.white, result.draw, result.black),
                ),
            )
        }

        return result
    }

    /**
     * The split on every board [tournamentId] has in play, with [viewerId]'s own
     * calls; a guest passes null and gets no calls of its own.
     */
    @Transactional(readOnly = true)
    fun tallies(
        tournamentId: String,
        viewerId: Long?,
    ): List<TournamentBoardVoteDto> {
        val gameIds =
            pairingRepository
                .findAllByTournamentIdAndFinishedAtIsNull(tournamentId)
                .sortedBy { it.boardNumber }
                .map { it.gameId }

        if (gameIds.isEmpty()) return emptyList()

        return tallies(gameIds, viewerId)
    }

    private fun tallies(
        gameIds: List<String>,
        viewerId: Long?,
    ): List<TournamentBoardVoteDto> {
        val counts = voteRepository.tally(gameIds).groupBy { it.gameId }
        val mine =
            viewerId
                ?.let { voteRepository.findPicks(it, gameIds) }
                .orEmpty()
                .associate { it.gameId to TournamentBoardVotePick.valueOf(it.pick) }

        return gameIds.map { gameId ->
            val byPick = counts[gameId].orEmpty().associate { it.pick to it.count }

            TournamentBoardVoteDto(
                gameId = gameId,
                white = byPick[TournamentBoardVotePick.WHITE.name] ?: 0,
                draw = byPick[TournamentBoardVotePick.DRAW.name] ?: 0,
                black = byPick[TournamentBoardVotePick.BLACK.name] ?: 0,
                mine = mine[gameId],
            )
        }
    }

    companion object {
        // Under the /topic/tournament subscribe rule, which already lets a guest in.
        const val TOPIC_VOTES = "/topic/tournament/%s/votes"
    }
}
