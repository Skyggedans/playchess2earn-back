package com.playchess2earn.chess.game

import com.antkorwin.xsync.XSync
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import org.springframework.cache.annotation.CachePut
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service

@Service
class RunningGamesService(
    private val gameMapper: GameMapper,
    private val gameRepository: GameRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val xSync: XSync<Long>,
    @param:Lazy private val self: RunningGamesService,
)  {
    @Cacheable(value = [CACHE_RUNNING_GAMES], key = "#userId")
    fun getRunningGames(userId: Long): List<StompGameDto> = gameRepository
        .findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusInOrderByUpdatedAtDesc(
            userId, userId, listOf(
                GameStatus.START,
                GameStatus.PROGRESS,
                GameStatus.OFFER_DRAW,
                GameStatus.OFFER_REVERT_MOVE,
                GameStatus.REVERT_MOVE
            )
        )
        .map {
            gameMapper.mapToStompDto(it)
        }

    fun sendRunningGames(userId: Long) {
        self.getRunningGames(userId).also {
            eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), USER_RUNNING, it))
        }
    }

    fun sendRunningGames(userId: Long, runningGames: List<StompGameDto>) {
        eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), USER_RUNNING, runningGames))
    }

    @CachePut(value = [CACHE_RUNNING_GAMES], key = "#userId")
    fun updateCacheForUser(userId: Long, game: Game): List<StompGameDto> =
        xSync.evaluate(userId) {
            self.getRunningGames(userId)
                .filterNot {
                    it.id == game.id
                }
                .let {
                    if (game.status.isInProgress || game.status == GameStatus.OFFER_REMATCH) {
                        listOf(gameMapper.mapToStompDto(game)) + it
                    } else {
                        it
                    }
                }
        }

    fun updateCachesAndSend(game: Game) {
        val whitePlayerId = game.lobby.whitePlayer!!.id!!
        val blackPlayerId = game.lobby.blackPlayer!!.id!!
        val whitePlayerRunningGames = self.updateCacheForUser(whitePlayerId, game)
        val blackPlayerRunningGames = self.updateCacheForUser(blackPlayerId, game)

        sendRunningGames(whitePlayerId, whitePlayerRunningGames)
        sendRunningGames(blackPlayerId, blackPlayerRunningGames)
    }

    companion object {
        private const val CACHE_RUNNING_GAMES = "running_games_cache"
        private const val USER_RUNNING = "/running"
    }
}