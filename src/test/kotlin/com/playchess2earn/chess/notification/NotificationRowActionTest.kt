package com.playchess2earn.chess.notification

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The three things a row carries beyond its headline (EG-761): a meta line, the
 * moment its offer runs out, and the button that acts on it.
 *
 * All three are nullable on the wire and left out of the frame when absent, so
 * a client that predates them reads the same JSON it always has.
 */
class NotificationRowActionTest {
    private val mapper =
        NotificationMapper(
            UserMapperImpl(),
            LobbyMapperImpl(
                UserMapperImpl(),
            ),
        )

    private val json = jacksonObjectMapper()

    @Test
    fun `a your-move row offers to make the move on its board`() {
        val dto = mapper.mapToStompDto(row(NotificationType.YOUR_MOVE, lobbyGame = lobbyGame("g1")))

        assertThat(dto.cta).isEqualTo(NotificationCta.MAKE_MOVE)
    }

    @Test
    fun `a tournament reminder offers the tournament and counts down to its start`() {
        val startsAt = Instant.parse("2026-11-21T18:00:00Z")
        val dto =
            mapper.mapToStompDto(
                row(
                    NotificationType.TOURNAMENT_STARTING,
                    targetId = "t9",
                    meta = "$250 prize fund",
                    deadlineAt = startsAt,
                ),
            )

        assertThat(dto.cta).isEqualTo(NotificationCta.OPEN_TOURNAMENT)
        assertThat(dto.deadline).isEqualTo(startsAt.toEpochMilli())
        assertThat(dto.meta).isEqualTo("$250 prize fund")
    }

    @Test
    fun `an arena board that is ready offers to play it`() {
        val dto = mapper.mapToStompDto(row(NotificationType.TOURNAMENT_GAME_READY, lobbyGame = lobbyGame("g2")))

        assertThat(dto.cta).isEqualTo(NotificationCta.PLAY_GAME)
    }

    @Test
    fun `a row whose link fell back to the lobby offers no button that would only land there`() {
        val dto = mapper.mapToStompDto(row(NotificationType.YOUR_MOVE))

        assertThat(dto.link).isEqualTo("/")
        assertThat(dto.cta).isNull()
    }

    @Test
    fun `a row with nothing to act on offers no button`() {
        val dto = mapper.mapToStompDto(row(NotificationType.DEPOSIT_CREDITED))

        assertThat(dto.cta).isNull()
        assertThat(dto.deadline).isNull()
        assertThat(dto.meta).isNull()
    }

    @Test
    fun `the frame names the meta line, the deadline in epoch milliseconds and the button under their short keys`() {
        val startsAt = Instant.parse("2026-11-21T18:00:00Z")
        val frame =
            json.readTree(
                json.writeValueAsString(
                    mapper.mapToStompDto(
                        row(
                            NotificationType.TOURNAMENT_STARTING,
                            targetId = "t9",
                            meta = "$250 prize fund",
                            deadlineAt = startsAt,
                        ),
                    ),
                ),
            )

        assertThat(frame["mt"].asText()).isEqualTo("$250 prize fund")
        assertThat(frame["dl"].isNumber).isTrue()
        assertThat(frame["dl"].asLong()).isEqualTo(startsAt.toEpochMilli())
        assertThat(frame["c"].asText()).isEqualTo("OPEN_TOURNAMENT")
    }

    @Test
    fun `a row without them leaves all three keys out of the frame, as an older server did`() {
        val frame = json.readTree(json.writeValueAsString(mapper.mapToStompDto(row(NotificationType.DEPOSIT_CREDITED))))

        assertThat(frame.has("mt")).isFalse()
        assertThat(frame.has("dl")).isFalse()
        assertThat(frame.has("c")).isFalse()
    }

    private fun row(
        type: NotificationType,
        lobbyGame: LobbyGame? = null,
        targetId: String? = null,
        meta: String? = null,
        deadlineAt: Instant? = null,
    ): Notification =
        Notification(
            id = 1,
            type = type,
            lobbyGame = lobbyGame,
            toUser = user(7, "bob"),
            targetId = targetId,
            meta = meta,
            deadlineAt = deadlineAt,
        ).apply {
            createdAt = Date()
        }

    private fun user(
        id: Long,
        nickname: String,
    ) = User(
        id = id,
        email = "$nickname@test",
        nickname = nickname,
        roles = emptyList(),
    )

    private fun lobbyGame(id: String) =
        LobbyGame(
            id = id,
            bet = BigDecimal.ZERO,
            timeLimit = GameTimeLimit.UNLIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            creatorNickname = "alice",
            type = GameType.PUBLIC,
            creator = user(3, "alice"),
        )
}
