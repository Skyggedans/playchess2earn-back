package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.WatchPulseDto
import com.playchess2earn.chess.shared.web.pushesOver
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.messaging.simp.SimpMessagingTemplate

/**
 * The five-second broadcast behind the Watch hub. Two frames leave each tick,
 * and the second one exists because the first cannot answer the masthead: the
 * snapshot is capped at thirty boards and carries no totals.
 */
class LiveGamesServiceTest {
    private val gameMapper = mock(GameMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val viewerCounts = mock(GameViewerCountService::class.java)
    private val socket = mock(SimpMessagingTemplate::class.java)
    private val verifiedGames = mock(VerifiedGamesProvider::class.java)

    private fun <T> nn(value: T?): T = value as T

    private fun dto(id: String) =
        StompGameDto(
            id = id,
            fen = "8/8/8/8/8/8/8/8 w - - 0 1",
            moves = listOf(StompGameMoveDto(
                    fromSquare = "e2",
                    toSquare = "e4",
                    uci = "e2e4",
                    time = 0L,
                    number = 1,
                )),
        )

    private fun service(
        games: List<String> = listOf("g1", "g2"),
        viewers: Map<String, Int> = mapOf("g1" to 12, "g2" to 3),
        running: Long = 284L,
        verifiedToday: Long = 12450L,
    ): LiveGamesService {
        val entities = games.map { mock(Game::class.java) }

        given(gameRepository.findTopRunning(anyList(), nn(any()))).willReturn(entities)
        given(gameRepository.countRunning(anyList())).willReturn(running)
        given(verifiedGames.verifiedGamesToday()).willReturn(verifiedToday)
        // The fixture reads in game ids; the service asks — and is answered —
        // in room names, so a board count cannot collide with a chat count.
        given(viewerCounts.counts(anyList()))
            .willReturn(viewers.mapKeys { GameViewerCountService.gameRoom(it.key) })

        entities.forEachIndexed { index, entity ->
            given(gameMapper.mapToStompDto(entity)).willReturn(dto(games[index]))
        }

        return LiveGamesService(gameMapper, gameRepository, viewerCounts, pushesOver(socket), verifiedGames)
    }

    @Suppress("UNCHECKED_CAST")
    private fun published(topic: String): Any {
        val captor = ArgumentCaptor.forClass(Any::class.java)

        verify(socket).convertAndSend(nn(eq(topic)), nn(captor.capture()))

        return captor.value
    }

    @Test
    fun eachBoardCarriesItsOwnHeadcount() {
        service().publishLiveGames()

        val games = published(LiveGamesService.TOPIC_GAMES_LIVE) as List<StompGameDto>

        assertThat(games.map { it.id to it.viewers })
            .containsExactly("g1" to 12, "g2" to 3)
    }

    @Test
    fun aBoardNobodyHasOpenedSaysZeroRatherThanNothing() {
        service(viewers = mapOf("g1" to 4)).publishLiveGames()

        val games = published(LiveGamesService.TOPIC_GAMES_LIVE) as List<StompGameDto>

        assertThat(games.single { it.id == "g2" }.viewers).isZero()
    }

    @Test
    fun theMoveListIsStillDroppedFromTheSnapshot() {
        service().publishLiveGames()

        val games = published(LiveGamesService.TOPIC_GAMES_LIVE) as List<StompGameDto>

        assertThat(games).allSatisfy { assertThat(it.moves).isNull() }
    }

    @Test
    fun thePulseCountsEveryLiveBoardNotJustThePublishedOnes() {
        service(running = 284L).publishLiveGames()

        val pulse = published(LiveGamesService.TOPIC_GAMES_LIVE_PULSE) as WatchPulseDto

        assertThat(pulse.boards).isEqualTo(284L)
        assertThat(pulse.watching).isEqualTo(15)
    }

    @Test
    fun thePulseAlsoCarriesTodaysVerifiedGames() {
        // The home page's anti-cheat card rides this frame rather than fetching
        // its own: the block beside it already subscribes to the pulse.
        service(verifiedToday = 12450L).publishLiveGames()

        val pulse = published(LiveGamesService.TOPIC_GAMES_LIVE_PULSE) as WatchPulseDto

        assertThat(pulse.verifiedToday).isEqualTo(12450L)
    }

    @Test
    fun theWholeSnapshotIsCountedInOneAsk() {
        service().publishLiveGames()

        // The service now asks for named rooms, so a board count and a chat count
        // cannot collide on a shared id space.
        verify(viewerCounts).counts(listOf("game:g1", "game:g2"))
    }

    @Test
    fun nothingLiveStillPublishesBothFrames() {
        service(games = emptyList(), viewers = emptyMap(), running = 0L).publishLiveGames()

        assertThat(published(LiveGamesService.TOPIC_GAMES_LIVE) as List<*>).isEmpty()

        val pulse = published(LiveGamesService.TOPIC_GAMES_LIVE_PULSE) as WatchPulseDto

        assertThat(pulse.boards).isZero()
        assertThat(pulse.watching).isZero()
    }
}
