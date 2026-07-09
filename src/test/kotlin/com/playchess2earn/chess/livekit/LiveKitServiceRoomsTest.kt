package com.playchess2earn.chess.livekit

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.storage.S3Properties
import io.livekit.server.EgressServiceClient
import io.livekit.server.RoomServiceClient
import livekit.LivekitModels.Room
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import retrofit2.Call
import retrofit2.Response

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
}
