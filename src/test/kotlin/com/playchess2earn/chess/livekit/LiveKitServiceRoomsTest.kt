package com.playchess2earn.chess.livekit

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.storage.S3Properties
import io.livekit.server.EgressServiceClient
import io.livekit.server.RoomServiceClient
import livekit.LivekitModels.ParticipantInfo
import livekit.LivekitModels.Room
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import retrofit2.Call
import retrofit2.Response
import java.io.IOException

class LiveKitServiceRoomsTest {

    private val roomServiceClient = mock(RoomServiceClient::class.java)

    private val service = LiveKitService(
        liveKitProps = LiveKitProperties(url = "u", key = "k", secret = "s"),
        s3Props = mock(S3Properties::class.java),
        roomServiceClient = roomServiceClient,
        egressServiceClient = mock(EgressServiceClient::class.java),
        gameRepository = mock(GameRepository::class.java),
        objectMapper = ObjectMapper(),
    )

    private fun <T> nn(value: T?): T = value as T

    /** The SDK's participants call for room g1. */
    private fun participantsCall(): Call<List<ParticipantInfo>> {
        @Suppress("UNCHECKED_CAST")
        val call = mock(Call::class.java) as Call<List<ParticipantInfo>>

        given(roomServiceClient.listParticipants("g1")).willReturn(call)

        return call
    }

    @Test
    fun returnsNamesOfActiveRooms() {
        val rooms = listOf(
            Room.newBuilder().setName("g1").build(),
            Room.newBuilder().setName("g2").build(),
        )
        @Suppress("UNCHECKED_CAST")
        val call = mock(Call::class.java) as Call<List<Room>>
        given(call.execute()).willReturn(Response.success(rooms))
        given(roomServiceClient.listRooms(nn(any()))).willReturn(call)

        assertThat(service.listActiveRoomNames()).containsExactly("g1", "g2")
    }

    @Test
    fun `a room's participants come back from one call`() {
        val participants =
            listOf(
                ParticipantInfo.newBuilder().setIdentity("player-7").build(),
                ParticipantInfo.newBuilder().setIdentity("player-8").build(),
            )
        val call = participantsCall()

        given(call.execute()).willReturn(Response.success(participants))

        assertThat(service.listParticipants("g1")).isEqualTo(participants)
        verify(call, times(1)).execute()
    }

    @Test
    fun `a room LiveKit does not know cannot be read`() {
        val call = participantsCall()

        given(call.execute()).willReturn(Response.error(404, "room not found".toResponseBody()))

        assertThatThrownBy { service.listParticipants("g1") }
            .isInstanceOf(LiveKitException::class.java)
            .extracting { (it as LiveKitException).statusCode }
            .isEqualTo(HttpStatus.BAD_GATEWAY)
        verify(call, times(1)).execute()
    }

    @Test
    fun `a network failure is not retried`() {
        // The poll asks again in five seconds; the retry loop's three attempts
        // and backoff would only hold the sweep's thread for longer.
        val call = participantsCall()

        given(call.execute()).willThrow(IOException("connection reset"))

        assertThatThrownBy { service.listParticipants("g1") }
            .isInstanceOf(LiveKitException::class.java)
            .extracting { (it as LiveKitException).statusCode }
            .isEqualTo(HttpStatus.BAD_GATEWAY)
        verify(call, times(1)).execute()
    }
}
