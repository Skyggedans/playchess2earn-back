package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.tournament.dto.TournamentStandingsStompDto
import com.playchess2earn.chess.tournament.dto.TournamentUserStompDto
import org.springframework.context.ApplicationEventPublisher
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.Instant

/**
 * Pushes the arena's shared state to whoever is watching it.
 *
 * Two destinations, split on what is safe to fan out. `/topic/tournament/{id}`
 * carries the scoreboard and nothing else — it is public, so a guest may watch
 * a running event, which means it must not carry anyone's prize, entry fee or
 * pairing. `/topic/user/{id}/tournament` carries the things that are one
 * player's business: that they have been paired, where they now stand, what
 * they were paid.
 *
 * Published as after-commit events rather than through `SimpMessagingTemplate`
 * directly, because every caller is inside a transaction and a broadcast that
 * escapes before the commit would announce a state the database may still roll
 * back.
 */
@Component
class TournamentBroadcaster(
    private val eventPublisher: ApplicationEventPublisher,
    private val socket: SimpMessagingTemplate,
) {
    /**
     * Tells everyone watching where the field now stands, once the transaction
     * that changed it commits.
     *
     * For callers inside a writing transaction — a score that escaped before
     * the commit would announce a standing the database may still roll back.
     */
    fun publishStandings(payload: TournamentStandingsStompDto) {
        eventPublisher.publishEvent(
            StompSendEvent(String.format(TOPIC_TOURNAMENT, payload.id), payload),
        )
    }

    /**
     * Sends the same scoreboard immediately, bypassing the after-commit path.
     *
     * For the subscribe hook, which runs in a read-only transaction with no
     * business change to wait for. The event path would be wrong twice over
     * there: Spring Modulith persists every such event into EVENT_PUBLICATION,
     * an INSERT that is illegal inside a read-only transaction and pointless
     * churn for an ephemeral snapshot. Same call `LiveGamesService` makes, for
     * the same reason.
     */
    fun sendStandingsNow(payload: TournamentStandingsStompDto) {
        socket.convertAndSend(String.format(TOPIC_TOURNAMENT, payload.id), payload)
    }

    /**
     * Tells one player something about their own arena — paired, moved, paid.
     *
     * `/topic/user/{id}/...` inherits the existing own-destination rule in the
     * security config, so this needs no new authorization.
     */
    fun publishToUser(
        userId: Long,
        payload: TournamentUserStompDto,
    ) {
        eventPublisher.publishEvent(
            StompSendToUserEvent(userId.toString(), USER_TOURNAMENT, payload),
        )
    }

    /** Tells a player their board is open and which colour they have. */
    fun publishPaired(
        userId: Long,
        tournamentId: String,
        gameId: String,
        boardNumber: Int,
        isWhite: Boolean,
    ) = publishToUser(
        userId,
        TournamentUserStompDto(
            tournamentId = tournamentId,
            kind = TournamentUserStompDto.Kind.PAIRED,
            serverNow = Instant.now().toEpochMilli(),
            gameId = gameId,
            boardNumber = boardNumber,
            colour = if (isWhite) "WHITE" else "BLACK",
        ),
    )

    /**
     * Tells a player their standing moved, after one of their games was scored.
     *
     * [points] is the player's total, not the award for that game: the client
     * shows it beside their rank, where a per-game figure would read as a
     * scoreboard that had lost most of its history.
     */
    fun publishRank(
        userId: Long,
        tournamentId: String,
        rank: Int,
        points: Int,
        isOnFire: Boolean,
    ) = publishToUser(
        userId,
        TournamentUserStompDto(
            tournamentId = tournamentId,
            kind = TournamentUserStompDto.Kind.RANK,
            serverNow = Instant.now().toEpochMilli(),
            rank = rank,
            points = points,
            onFire = isOnFire,
        ),
    )

    /**
     * Tells a player where they finished and what it paid.
     *
     * Sent for a free arena too, with a prize of zero — the place is the whole
     * result there. Never sent for a cancelled event: nobody finished anywhere,
     * and a frame would have to invent a position to carry.
     */
    fun publishSettled(
        userId: Long,
        tournamentId: String,
        rank: Int,
        points: Int,
        isOnFire: Boolean,
        prize: BigDecimal,
    ) = publishToUser(
        userId,
        TournamentUserStompDto(
            tournamentId = tournamentId,
            kind = TournamentUserStompDto.Kind.SETTLED,
            serverNow = Instant.now().toEpochMilli(),
            rank = rank,
            points = points,
            onFire = isOnFire,
            prize = prize,
        ),
    )

    companion object {
        const val TOPIC_TOURNAMENT = "/topic/tournament/%s"
        const val USER_TOURNAMENT = "/tournament"
    }
}
