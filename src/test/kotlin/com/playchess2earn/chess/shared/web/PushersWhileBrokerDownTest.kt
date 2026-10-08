package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.game.GameException
import com.playchess2earn.chess.game.GameMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.game.LiveGamesService
import com.playchess2earn.chess.game.VerifiedGamesProvider
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.player.PlayerPresenceBroadcaster
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.PresenceProperties
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.event.AfterCommitListener
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import java.time.Clock
import java.util.stream.Stream

/**
 * Every component that sends a frame, while the relay has no broker (EG-509).
 *
 * These are the ones that called a messaging template themselves rather than
 * through an after-commit event: scheduled broadcasts, the refusal of a STOMP
 * command, the answer to a SUBSCRIBE. Each now goes through [StompPushes], and
 * [com.playchess2earn.chess.StompPushBoundaryTest] keeps it that way. Here
 * each one meets the outage: its frames are dropped and counted, and it
 * returns, every frame after a refused one still tried -- the live boards'
 * pulse used to be skipped whenever their snapshot was refused.
 */
class PushersWhileBrokerDownTest {
    /** A component sending its frames, and how many it sends. */
    class Pusher(
        val frames: Int,
        val push: (StompPushes) -> Unit,
    )

    @ParameterizedTest
    @MethodSource("pushers")
    fun `drops its frames, counts them, and returns`(pusher: Pusher) {
        val broker = BrokerDown()

        assertThatCode { pusher.push(broker.pushes) }.doesNotThrowAnyException()

        assertThat(broker.dropped()).isEqualTo(pusher.frames.toDouble())
    }

    companion object {
        @JvmStatic
        fun pushers(): Stream<Arguments> =
            Stream.of(
                pusher("AfterCommitListener, a room's frame", frames = 1) { pushes ->
                    afterCommit(pushes).onStompSend(StompSendEvent("/topic/game/g1/presence", mapOf("wo" to true)))
                },
                pusher("AfterCommitListener, a player's own frame", frames = 1) { pushes ->
                    afterCommit(pushes).onStompSendToUser(StompSendToUserEvent("7", "/running", emptyList<Any>()))
                },
                pusher("LiveGamesService, the live boards and their pulse", frames = 2) { pushes ->
                    LiveGamesService(
                        mock(GameMapper::class.java),
                        mock(GameRepository::class.java),
                        mock(GameViewerCountService::class.java),
                        pushes,
                        mock(VerifiedGamesProvider::class.java),
                    ).publishLiveGames()
                },
                pusher("PlayerPresenceBroadcaster, the catalog's presence", frames = 1) { pushes ->
                    playersCatalog(pushes).publish()
                },
                pusher("ControllerAdvice, a refused command", frames = 1) { pushes ->
                    ControllerAdvice(pushes).handleMessageException(
                        GameException(StompErrorCode.MOVE_NOT_VALID, "no", "g-1"),
                        sentBy(5L),
                        mock(Message::class.java),
                    )
                },
                pusher("SubscriptionReplies, the answer to a SUBSCRIBE", frames = 1) { pushes ->
                    SubscriptionReplies(pushes).send("s1", "sub-1", "/topic/user/5/running", emptyList<Any>())
                },
            )

        private fun pusher(
            name: String,
            frames: Int,
            push: (StompPushes) -> Unit,
        ): Arguments = Arguments.of(Named.of(name, Pusher(frames, push)))

        private fun afterCommit(pushes: StompPushes) =
            AfterCommitListener(
                mock(EmailService::class.java),
                mock(LiveKitService::class.java),
                mock(RecordingService::class.java),
                pushes,
            )

        /** Somebody was in the last snapshot and is gone now: one frame to send. */
        private fun playersCatalog(pushes: StompPushes): PlayerPresenceBroadcaster {
            val redis = mock(StringRedisTemplate::class.java)

            @Suppress("UNCHECKED_CAST")
            val hash = mock(HashOperations::class.java) as HashOperations<String, String, String>

            given(redis.opsForHash<String, String>()).willReturn(hash)
            given(hash.entries(anyString())).willReturn(mapOf("42" to "O"))

            return PlayerPresenceBroadcaster(
                mock(GameRepository::class.java),
                mock(OnlinePresenceService::class.java),
                mock(UserSettingsRepository::class.java),
                PresenceProperties(),
                redis,
                pushes,
                Clock.systemUTC(),
            )
        }

        private fun sentBy(id: Long): SimpMessageHeaderAccessor =
            SimpMessageHeaderAccessor.create().apply {
                val principal =
                    UserPrincipal(User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER)))

                user = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
            }
    }
}
