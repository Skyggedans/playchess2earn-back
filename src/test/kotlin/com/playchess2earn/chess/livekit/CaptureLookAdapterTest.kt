package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.CaptureBoard
import com.playchess2earn.chess.game.GameCaptureProperties
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.lobby.CaptureSource
import com.playchess2earn.chess.lobby.SeatCaptureService
import livekit.LivekitModels.ParticipantInfo
import livekit.LivekitModels.TrackInfo
import livekit.LivekitModels.TrackSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.time.Instant

/**
 * What the capture rule reads off a Full game's room (GR-PRES-17, EG-639): a
 * seat is lapsed when a source it must keep live is not published and unmuted
 * under its own player's identity, once the round's start window is over.
 */
class CaptureLookAdapterTest {
    private val liveKitService = mock(LiveKitService::class.java)
    private val recordingRepository = mock(GameRecordingRepository::class.java)
    private val seatCapture = mock(SeatCaptureService::class.java)
    private val adapter =
        CaptureLookAdapter(
            liveKitService = liveKitService,
            recordingRepository = recordingRepository,
            seatCapture = seatCapture,
            capture = GameCaptureProperties(),
        )

    /** Round 1 of g1: player 7 sits white, player 8 black. */
    private val board = CaptureBoard(gameId = "g1", roundNumber = 1, whiteUserId = 7L, blackUserId = 8L)

    private val cameraAndMicrophone = setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE)

    @BeforeEach
    fun aRoundRecordingForAMinute() {
        recording(RecordingStatus.RECORDING, startedAt = Instant.now().minusSeconds(60))
        required(7L, cameraAndMicrophone)
        required(8L, cameraAndMicrophone)
    }

    private fun recording(
        status: RecordingStatus,
        startedAt: Instant?,
    ) {
        given(recordingRepository.findByGameIdAndRoundNumber("g1", 1)).willReturn(
            GameRecording(
                id = "r1",
                gameId = "g1",
                roundNumber = 1,
                status = status,
                recordingStartedAt = startedAt,
            ),
        )
    }

    private fun required(
        userId: Long,
        sources: Set<CaptureSource>,
    ) {
        given(seatCapture.requiredSources("g1", userId)).willReturn(sources)
    }

    private fun room(vararg participants: ParticipantInfo) {
        given(liveKitService.listParticipants("g1")).willReturn(participants.toList())
    }

    private fun participant(
        identity: String,
        vararg tracks: TrackInfo,
    ): ParticipantInfo =
        ParticipantInfo
            .newBuilder()
            .setIdentity(identity)
            .addAllTracks(tracks.toList())
            .build()

    private fun track(
        source: TrackSource,
        muted: Boolean = false,
    ): TrackInfo =
        TrackInfo
            .newBuilder()
            .setSid("TR_$source")
            .setSource(source)
            .setMuted(muted)
            .build()

    private fun cameraAndMicrophoneOf(identity: String): ParticipantInfo =
        participant(identity, track(TrackSource.CAMERA), track(TrackSource.MICROPHONE))

    @Test
    fun `a seat missing its declared screen is lapsed`() {
        required(7L, setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE, CaptureSource.SCREEN_SHARE))
        room(cameraAndMicrophoneOf("player-7"), cameraAndMicrophoneOf("player-8"))

        assertThat(adapter.lapsedSides(board)).containsExactly(GameSide.WHITE)
    }

    @Test
    fun `a published but muted microphone counts as missing`() {
        // LiveKit sends no webhook for a mute, so the poll is what sees this.
        room(
            participant("player-7", track(TrackSource.CAMERA), track(TrackSource.MICROPHONE, muted = true)),
            cameraAndMicrophoneOf("player-8"),
        )

        assertThat(adapter.lapsedSides(board)).containsExactly(GameSide.WHITE)
    }

    @Test
    fun `a seat with every required source live is not lapsed`() {
        required(7L, setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE, CaptureSource.SCREEN_SHARE))
        room(
            participant(
                "player-7",
                track(TrackSource.CAMERA),
                track(TrackSource.MICROPHONE),
                track(TrackSource.SCREEN_SHARE),
            ),
            cameraAndMicrophoneOf("player-8"),
        )

        assertThat(adapter.lapsedSides(board)).isEmpty()
    }

    @Test
    fun `a seat nothing is required of is never lapsed`() {
        required(7L, emptySet())
        required(8L, emptySet())
        room()

        assertThat(adapter.lapsedSides(board)).isNotNull().isEmpty()
    }

    @Test
    fun `nothing is lapsed inside the start window`() {
        recording(RecordingStatus.RECORDING, startedAt = Instant.now().minusSeconds(10))

        assertThat(adapter.lapsedSides(board)).isNotNull().isEmpty()
        verify(liveKitService, never()).listParticipants(anyString())
    }

    @Test
    fun `a round that is not being recorded cannot be judged`() {
        recording(RecordingStatus.FAILED, startedAt = Instant.now().minusSeconds(60))

        assertThat(adapter.lapsedSides(board)).isNull()

        given(recordingRepository.findByGameIdAndRoundNumber("g1", 1)).willReturn(null)

        assertThat(adapter.lapsedSides(board)).isNull()

        // Still starting: egress_started has not set the time-zero yet.
        recording(RecordingStatus.RECORDING, startedAt = null)

        assertThat(adapter.lapsedSides(board)).isNull()
        verify(liveKitService, never()).listParticipants(anyString())
    }

    @Test
    fun `a room LiveKit cannot list cannot be judged`() {
        given(liveKitService.listParticipants("g1")).willThrow(LiveKitException(HttpStatus.BAD_GATEWAY, "unreachable"))

        assertThat(adapter.lapsedSides(board)).isNull()
    }

    @Test
    fun `a spectator's tracks never stand in for a player's`() {
        room(
            participant(
                "spectator-abc",
                track(TrackSource.CAMERA),
                track(TrackSource.MICROPHONE),
                track(TrackSource.SCREEN_SHARE),
            ),
            participant("player-7"),
            cameraAndMicrophoneOf("player-8"),
        )

        assertThat(adapter.lapsedSides(board)).containsExactly(GameSide.WHITE)
    }

    @Test
    fun `a screen's audio is not the screen`() {
        required(8L, setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE, CaptureSource.SCREEN_SHARE))
        room(
            cameraAndMicrophoneOf("player-7"),
            participant(
                "player-8",
                track(TrackSource.CAMERA),
                track(TrackSource.MICROPHONE),
                track(TrackSource.SCREEN_SHARE_AUDIO),
            ),
        )

        assertThat(adapter.lapsedSides(board)).containsExactly(GameSide.BLACK)
    }
}
