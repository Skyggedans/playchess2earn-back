package com.playchess2earn.chess.livekit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ParticipantIdentityTest {
    @Test
    fun `a player's seat identity reads back as their id`() {
        assertThat(playerIdentity(7L)).isEqualTo("player-7")
        assertThat(playerIdOf(playerIdentity(7L))).isEqualTo(7L)
    }

    @Test
    fun `an identity no seat token mints names no player`() {
        assertThat(playerIdOf("spectator-abc123")).isNull()
        assertThat(playerIdOf("EG_abc123")).isNull()
        assertThat(playerIdOf("7")).isNull()
        assertThat(playerIdOf("player-")).isNull()
        assertThat(playerIdOf("player-abc")).isNull()
        assertThat(playerIdOf("player-+7")).isNull()
        assertThat(playerIdOf("player-007")).isNull()
    }
}
