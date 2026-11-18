package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.puzzle.dto.PuzzleSessionStompDto
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Pushes shared session state to the people in it.
 *
 * The split is deliberate: a solver's own actions go over REST, because they
 * need an ordered, idempotent request/response that hands back the next puzzle.
 * What has to fan out is the *scoreboard* — who is where, how long is left — and
 * that is what travels here.
 *
 * Published as after-commit events rather than through `SimpMessagingTemplate`
 * directly, because every caller is inside a transaction and a broadcast that
 * escapes before the commit would announce a state the database may still roll
 * back.
 *
 * The payload never carries a position or a solution: a duel opponent watching
 * the same topic must not be handed the puzzle they are racing you to solve.
 */
@Component
class PuzzleBroadcaster(
    private val eventPublisher: ApplicationEventPublisher,
    private val ratingService: PuzzleRatingService,
) {
    /** Tells every participant where the session now stands. */
    fun publishSession(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ) {
        eventPublisher.publishEvent(
            StompSendEvent(
                String.format(TOPIC_SESSION, session.id),
                toStompDto(session, players),
            ),
        )
    }

    /**
     * Tells one user something about their own session — matched, started,
     * settled.
     *
     * `/topic/user/{id}/...` inherits the existing own-destination rule in the
     * security config, so this needs no new authorization.
     */
    fun publishToUser(
        userId: Long,
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ) {
        eventPublisher.publishEvent(
            StompSendToUserEvent(
                userId.toString(),
                USER_PUZZLE,
                toStompDto(session, players),
            ),
        )
    }

    /**
     * Carries each player's puzzle rating and verified title, the same as the
     * REST session: the client folds this frame over that one, and a field
     * missing here would blank the duel card's badge on the first broadcast.
     */
    fun toStompDto(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
    ): PuzzleSessionStompDto {
        val ratings = ratingService.ratingsOf(players.mapNotNull { it.user.id })

        return PuzzleSessionStompDto(
            id = session.id,
            mode = session.mode,
            status = session.status,
            seats = session.seats,
            seatsTaken = players.size,
            startsAt = session.startedAt?.toEpochMilli(),
            deadlineAt = session.deadlineAt?.toEpochMilli(),
            serverNow = Instant.now().toEpochMilli(),
            players =
                players.map {
                    PuzzleSessionStompDto.Player(
                        nickname = it.user.nickname,
                        avatarUrl = it.user.avatarUrl,
                        score = it.score,
                        solved = it.solved,
                        misses = it.misses,
                        isDone = it.finishedAt != null,
                        rating = ratings[it.user.id],
                        title = it.user.verifiedTitle(),
                        finished = it.finishedAt != null,
                    )
                },
        )
    }

    companion object {
        const val TOPIC_SESSION = "/topic/puzzle/session/%s"
        const val USER_PUZZLE = "/puzzle"
    }
}
