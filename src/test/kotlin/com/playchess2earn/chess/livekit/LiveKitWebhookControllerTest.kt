package com.playchess2earn.chess.livekit

import io.livekit.server.WebhookReceiver
import livekit.LivekitModels.ParticipantInfo
import livekit.LivekitModels.Room
import livekit.LivekitModels.TrackInfo
import livekit.LivekitModels.TrackSource
import livekit.LivekitWebhook.WebhookEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/**
 * The LiveKit webhook's track events (GR-PRES-17, EG-639): a player's camera,
 * microphone or screen appearing or going away has the capture monitor look
 * at the room at once instead of at the next poll, a spectator's track never
 * does, and the webhook answers 200 whatever the look does, so LiveKit never
 * retries it. A camera's track still feeds camera presence.
 */
class LiveKitWebhookControllerTest {
    private val webhookReceiver = mock(WebhookReceiver::class.java)
    private val recordingService = mock(RecordingService::class.java)
    private val cameraPresenceService = mock(CameraPresenceService::class.java)
    private val recordingRepository = mock(GameRecordingRepository::class.java)
    private val captureMonitor = mock(CaptureMonitorService::class.java)
    private val controller =
        LiveKitWebhookController(
            webhookReceiver = webhookReceiver,
            recordingService = recordingService,
            cameraPresenceService = cameraPresenceService,
            recordingRepository = recordingRepository,
            captureMonitor = captureMonitor,
        )

    /** LiveKit posts [event] for a [source] track of [identity] in room g1. */
    private fun received(
        event: String,
        source: TrackSource,
        identity: String = "player-7",
    ) {
        given(webhookReceiver.receive(BODY, AUTHORIZATION)).willReturn(
            WebhookEvent
                .newBuilder()
                .setEvent(event)
                .setRoom(Room.newBuilder().setName("g1"))
                .setParticipant(ParticipantInfo.newBuilder().setIdentity(identity))
                .setTrack(TrackInfo.newBuilder().setSid("TR_$source").setSource(source))
                .build(),
        )
    }

    private fun answer(): Int = controller.receive(BODY, AUTHORIZATION).statusCode.value()

    @Test
    fun `a player's screen share going away is looked at at once`() {
        received("track_unpublished", TrackSource.SCREEN_SHARE)

        assertThat(answer()).isEqualTo(200)
        verify(captureMonitor).recheckSoon("g1")
    }

    @Test
    fun `a player's microphone appearing is looked at at once`() {
        received("track_published", TrackSource.MICROPHONE)

        assertThat(answer()).isEqualTo(200)
        verify(captureMonitor).recheckSoon("g1")
    }

    @Test
    fun `a spectator's track is not a capture event`() {
        received("track_published", TrackSource.CAMERA, identity = "spectator-abc")

        assertThat(answer()).isEqualTo(200)
        verify(captureMonitor, never()).recheckSoon(anyString())
    }

    @Test
    fun `a camera track still feeds camera presence`() {
        given(recordingRepository.findFirstByGameIdOrderByRoundNumberDesc("g1")).willReturn(
            GameRecording(id = "r1", gameId = "g1", roundNumber = 1, status = RecordingStatus.RECORDING),
        )
        received("track_published", TrackSource.CAMERA)

        assertThat(answer()).isEqualTo(200)
        verify(cameraPresenceService).markPublished("g1", 1, "player-7")
        verify(captureMonitor).recheckSoon("g1")
    }

    @Test
    fun `a recheck that throws still answers 200`() {
        // A 5xx here would have LiveKit post the same event again, and the
        // poll looks at the room within five seconds regardless.
        received("track_unpublished", TrackSource.MICROPHONE)
        willThrow(IllegalStateException("executor saturated")).given(captureMonitor).recheckSoon("g1")

        assertThat(answer()).isEqualTo(200)
    }

    private companion object {
        const val BODY = "{}"
        const val AUTHORIZATION = "Bearer signed"
    }
}
