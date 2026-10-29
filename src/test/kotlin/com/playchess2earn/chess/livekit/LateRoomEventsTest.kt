package com.playchess2earn.chess.livekit

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AfterCommitListener
import com.playchess2earn.chess.shared.event.CreateLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.DeleteLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.NoTransactions
import com.playchess2earn.chess.shared.event.StartRecordingEvent
import com.playchess2earn.chess.shared.event.StopRecordingEvent
import com.playchess2earn.chess.shared.storage.S3Properties
import com.playchess2earn.chess.shared.web.StompPushes
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import io.livekit.server.EgressServiceClient
import io.livekit.server.RoomServiceClient
import livekit.LivekitEgress.EgressInfo
import livekit.LivekitModels.Room
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.verification.VerificationMode
import org.slf4j.LoggerFactory
import retrofit2.Call
import retrofit2.Response
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.math.BigDecimal
import java.util.Optional

/**
 * A LiveKit event that comes late touches only the round it names (EG-546).
 *
 * Every round of a rematch series plays in one room, named after the game.
 * The after-commit listeners create it, record it and delete it by that name
 * alone, and an event can run long after it was published: Modulith resubmits
 * one whose replica stopped before marking it done (EG-510), five minutes or
 * more later. A delete for round 1 that came round again once round 2 had
 * begun tore down the room and the egress of the round being played.
 *
 * The board is read when the event is handled: a room or a recording is
 * started only for the round being played, a room is deleted only once the
 * round it names has ended and no other has begun, and a stop never reaches
 * for a later round's egress. A publication from before the round was carried
 * is judged by the board alone, with a WARN. Driven through the real listener
 * into the real [LiveKitService] and [RecordingService], over mocked LiveKit
 * clients.
 */
class LateRoomEventsTest {
    private val rooms = mock(RoomServiceClient::class.java)
    private val egress = mock(EgressServiceClient::class.java)
    private val games = mock(GameRepository::class.java)
    private val recordings = mock(GameRecordingRepository::class.java)

    private val liveKit =
        LiveKitService(
            liveKitProps = LiveKitProperties(url = "u", key = "k", secret = "s", maxRetries = 0),
            s3Props = S3Properties(bucket = "recordings"),
            roomServiceClient = rooms,
            egressServiceClient = egress,
            gameRepository = games,
            objectMapper = ObjectMapper(),
        )

    private val listener =
        AfterCommitListener(
            mock(EmailService::class.java),
            liveKit,
            RecordingService(
                liveKitService = liveKit,
                repo = recordings,
                gameRepository = games,
                roundRepository = mock(GameRoundRepository::class.java),
                s3Props = S3Properties(bucket = "recordings"),
                s3Presigner = mock(S3Presigner::class.java),
                recordingAccess = RecordingAccess(mock(RecordingReviewPort::class.java)),
                transactionManager = NoTransactions(),
            ),
            mock(StompPushes::class.java),
        )

    private val appender = ListAppender<ILoggingEvent>()
    private val loggers =
        listOf(LiveKitService::class.java, RecordingService::class.java).map { LoggerFactory.getLogger(it) as Logger }

    @BeforeEach
    fun captureLog() {
        appender.start()
        loggers.forEach { it.addAppender(appender) }
    }

    @BeforeEach
    fun answerLiveKit() {
        // Each answer is built before the stub that returns it: Mockito
        // refuses a stub begun inside another.
        val room = answering(Room.getDefaultInstance())
        val deleted = answering<Void?>(null)
        val noEgress = answering(emptyList<EgressInfo>())

        given(rooms.createRoom(anyString(), any(), any(), any(), any(), any(), any(), any(), any())).willReturn(room)
        given(rooms.deleteRoom(anyString())).willReturn(deleted)
        given(egress.listEgress(any(), any(), any())).willReturn(noEgress)
    }

    @AfterEach
    fun releaseLog() {
        loggers.forEach { it.detachAppender(appender) }
    }

    // ---- delete ---------------------------------------------------------------------

    @Test
    fun `a delete for round 1 that comes once the rematch is under way leaves round 2's room alone`() {
        boardOn(round = 2, GameStatus.PROGRESS)

        listener.onDeleteLiveKitRoom(DeleteLiveKitRoomEvent(GAME, roundNumber = 1))

        verify(rooms, never()).deleteRoom(anyString())
        assertThat(warnings()).singleElement().asString().contains(GAME)
    }

    @ParameterizedTest
    @EnumSource(value = GameStatus::class, names = ["RESIGN", "OFFER_REMATCH"])
    fun `a delete for the round that ended deletes the room`(status: GameStatus) {
        boardOn(round = 1, status)

        listener.onDeleteLiveKitRoom(DeleteLiveKitRoomEvent(GAME, roundNumber = 1))

        verify(rooms).deleteRoom(GAME)
    }

    // ---- create and start ------------------------------------------------------------

    @Test
    fun `a create or a recording start for a round the board has left does nothing`() {
        boardOn(round = 2, GameStatus.PROGRESS)

        listener.onCreateLiveKitRoom(CreateLiveKitRoomEvent(GAME, roundNumber = 1))
        listener.onStartRecording(StartRecordingEvent(GAME, roundNumber = 1))

        verifyNoInteractions(rooms, egress)
        verify(recordings, never()).save(any())
        assertThat(warnings()).hasSize(2)
    }

    @Test
    fun `a create or a recording start for a round that is over does nothing`() {
        boardOn(round = 1, GameStatus.RESIGN)

        listener.onCreateLiveKitRoom(CreateLiveKitRoomEvent(GAME, roundNumber = 1))
        listener.onStartRecording(StartRecordingEvent(GAME, roundNumber = 1))

        verifyNoInteractions(rooms, egress)
        verify(recordings, never()).save(any())
    }

    @Test
    fun `a create and a recording start for the round being played go ahead`() {
        boardOn(round = 2, GameStatus.START)

        listener.onCreateLiveKitRoom(CreateLiveKitRoomEvent(GAME, roundNumber = 2))
        listener.onStartRecording(StartRecordingEvent(GAME, roundNumber = 2))

        created()
        verify(recordings).save(nn(any(GameRecording::class.java)))
    }

    // ---- stop -------------------------------------------------------------------------

    @Test
    fun `a stop for round 1 with no egress of its own does not stop the egresses of round 2`() {
        // Round 1's start never got as far as LiveKit's answer; stopping by
        // room would stop every egress in it, round 2's among them.
        boardOn(round = 2, GameStatus.PROGRESS)
        given(recordings.findByGameIdAndRoundNumber(GAME, 1))
            .willReturn(GameRecording(id = "r1", gameId = GAME, roundNumber = 1, status = RecordingStatus.REQUESTING))

        listener.onStopRecording(StopRecordingEvent(GAME, roundNumber = 1))

        verifyNoInteractions(egress)
    }

    @Test
    fun `a stop for the round that just ended, with no egress id yet, stops the room's egress`() {
        boardOn(round = 1, GameStatus.RESIGN)
        given(recordings.findByGameIdAndRoundNumber(GAME, 1))
            .willReturn(GameRecording(id = "r1", gameId = GAME, roundNumber = 1, status = RecordingStatus.REQUESTING))

        listener.onStopRecording(StopRecordingEvent(GAME, roundNumber = 1))

        verify(egress).listEgress(GAME, null, true)
    }

    // ---- a publication stored before the round was carried ----------------------------

    @Test
    fun `an old delete with no round deletes the room of a board that is over, with a WARN`() {
        boardOn(round = 1, GameStatus.RESIGN)

        listener.onDeleteLiveKitRoom(DeleteLiveKitRoomEvent(GAME))

        verify(rooms).deleteRoom(GAME)
        assertThat(warnings()).anySatisfy { assertThat(it).contains(GAME).contains("no round") }
    }

    @Test
    fun `an old delete with no round leaves the room of a board being played, with a WARN`() {
        boardOn(round = 2, GameStatus.PROGRESS)

        listener.onDeleteLiveKitRoom(DeleteLiveKitRoomEvent(GAME))

        verify(rooms, never()).deleteRoom(anyString())
        assertThat(warnings()).anySatisfy { assertThat(it).contains(GAME).contains("no round") }
    }

    @Test
    fun `an old create with no round creates the room of a board being played, and none for a board that is over`() {
        boardOn(round = 2, GameStatus.PROGRESS)
        listener.onCreateLiveKitRoom(CreateLiveKitRoomEvent(GAME))
        created()

        boardOn(round = 2, GameStatus.RESIGN)
        listener.onCreateLiveKitRoom(CreateLiveKitRoomEvent(GAME))
        created()

        assertThat(warnings().filter { it.contains("no round") }).hasSize(2)
    }

    private fun boardOn(
        round: Int,
        status: GameStatus,
    ) {
        given(games.findById(GAME)).willReturn(
            Optional.of(
                Game(
                    id = GAME,
                    lobby = LOBBY,
                    allMoves = emptyList(),
                    timeLimit = GameTimeLimit.LIMITED,
                    status = status,
                    currentRoundNumber = round,
                    whitePlayerNickname = "alice",
                    blackPlayerNickname = "bob",
                ),
            ),
        )
    }

    /** LiveKit's createRoom as the service calls it: the arguments after the third left to their defaults. */
    private fun created(mode: VerificationMode = times(1)) =
        verify(rooms, mode).createRoom(nn(eq(GAME)), eq(60), eq(0), any(), any(), any(), any(), any(), any())

    private fun <T> answering(body: T?): Call<T> {
        @Suppress("UNCHECKED_CAST")
        val call = mock(Call::class.java) as Call<T>

        given(call.execute()).willReturn(Response.success(body))

        return call
    }

    private fun warnings(): List<String> = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val GAME = "g1"

        val ALICE = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))

        val LOBBY =
            LobbyGame(
                id = GAME,
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.LIMITED,
                time = 180_000,
                variant = GameVariant.CLASSIC,
                recordable = true,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = ALICE,
            )
    }
}
