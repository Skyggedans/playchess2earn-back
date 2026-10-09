package com.playchess2earn.chess.shared.event

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * `roundNumber` on the room events (EG-546), as `event_publication` stores
 * them. A publication stored before the field existed has to keep reading, or
 * EG-510 resubmits it until it is dead; it reads with no round, which the
 * listener judges by the board alone.
 */
class RoomRoundWireTest {
    private val serializer = modulithEventSerializer()

    @Test
    fun `a room event stored before roundNumber existed still reads, with none`() {
        assertThat(serializer.deserialize("""{"gameId":"g1"}""", CreateLiveKitRoomEvent::class.java))
            .isEqualTo(CreateLiveKitRoomEvent("g1", roundNumber = null))
        assertThat(serializer.deserialize("""{"gameId":"g1"}""", DeleteLiveKitRoomEvent::class.java))
            .isEqualTo(DeleteLiveKitRoomEvent("g1", roundNumber = null))
    }

    @Test
    fun `a room event keeps its round through the store`() {
        val created = CreateLiveKitRoomEvent("g1", roundNumber = 2)
        val deleted = DeleteLiveKitRoomEvent("g1", roundNumber = 2)

        assertThat(serializer.serialize(deleted).toString()).contains("\"roundNumber\":2")
        assertThat(serializer.deserialize(serializer.serialize(created), CreateLiveKitRoomEvent::class.java)).isEqualTo(created)
        assertThat(serializer.deserialize(serializer.serialize(deleted), DeleteLiveKitRoomEvent::class.java)).isEqualTo(deleted)
    }
}
