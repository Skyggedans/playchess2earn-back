package com.playchess2earn.chess.shared.security

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.messaging.support.MessageBuilder
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.messaging.access.intercept.AuthorizationChannelInterceptor
import org.springframework.security.messaging.access.intercept.MessageMatcherDelegatingAuthorizationManager
import org.springframework.security.messaging.context.SecurityContextChannelInterceptor
import org.springframework.util.AntPathMatcher

/**
 * The STOMP rules as a decision table (EG-523): who may SEND where and
 * SUBSCRIBE to what.
 *
 * The SUBSCRIBE rows are a contract with the client. Every destination the
 * Flutter app, the e2e scripts and the canary subscribe to is listed here,
 * each with its `/errors` companion. A refused SUBSCRIBE is an ERROR frame
 * that closes the whole socket, so a destination missing from the allow-list
 * takes the page down with it. A new topic needs a row here.
 */
class WebSocketMessageAuthorizationTest {
    // Built by hand: the suite has no Spring context. In the app the builder's
    // path matcher comes from SimpAnnotationMethodMessageHandler, which is an
    // AntPathMatcher because no PathPatternMessageMatcher.Builder bean is
    // declared. Declaring one would switch the app to PathPattern matching,
    // and this table would no longer test the manager the app runs.
    private val manager =
        buildMessageAuthorization(
            MessageMatcherDelegatingAuthorizationManager.builder().simpDestPathMatcher(AntPathMatcher()),
        )

    private fun granted(
        who: Authentication,
        type: SimpMessageType,
        destination: String?,
    ): Boolean = manager.authorize({ who }, message(type, destination, who))?.isGranted == true

    @ParameterizedTest(name = "{0} may not SEND to {1}")
    @MethodSource("brokerDestinations")
    fun `nobody publishes to the broker`(
        who: String,
        destination: String,
    ) {
        assertThat(granted(subject(who), SimpMessageType.MESSAGE, destination)).isFalse()
    }

    @ParameterizedTest(name = "{0} may SEND to {1}")
    @MethodSource("appDestinations")
    fun `a signed-in client sends its commands to the application`(
        who: String,
        destination: String,
    ) {
        assertThat(granted(subject(who), SimpMessageType.MESSAGE, destination)).isTrue()
    }

    @ParameterizedTest(name = "a guest may not SEND to {0}")
    @MethodSource("guestRefusedSends")
    fun `a guest sends nothing`(destination: String) {
        assertThat(granted(GUEST, SimpMessageType.MESSAGE, destination)).isFalse()
    }

    @ParameterizedTest(name = "{0} may SUBSCRIBE to {1}")
    @MethodSource("publicSubscriptions")
    fun `the public topics are open to anyone`(
        who: String,
        destination: String,
    ) {
        assertThat(granted(subject(who), SimpMessageType.SUBSCRIBE, destination)).isTrue()
    }

    @ParameterizedTest(name = "SUBSCRIBE to {0}")
    @MethodSource("puzzleSubscriptions")
    fun `a puzzle session is for signed-in players`(destination: String) {
        assertThat(granted(USER_7, SimpMessageType.SUBSCRIBE, destination)).isTrue()
        assertThat(granted(GUEST, SimpMessageType.SUBSCRIBE, destination)).isFalse()
    }

    @ParameterizedTest(name = "user 7 may SUBSCRIBE to {0}")
    @MethodSource("ownSubscriptions")
    fun `a user follows their own topics`(destination: String) {
        assertThat(granted(USER_7, SimpMessageType.SUBSCRIBE, destination)).isTrue()
        assertThat(granted(SERVICE_7, SimpMessageType.SUBSCRIBE, destination)).isTrue()
    }

    @ParameterizedTest(name = "nobody but user 7 may SUBSCRIBE to {0}")
    @MethodSource("ownSubscriptions")
    fun `nobody else follows a user's topics`(destination: String) {
        assertThat(granted(USER_8, SimpMessageType.SUBSCRIBE, destination)).isFalse()
        assertThat(granted(GUEST, SimpMessageType.SUBSCRIBE, destination)).isFalse()
    }

    @ParameterizedTest(name = "{0} may not SUBSCRIBE to {1}")
    @MethodSource("patternSubscriptions")
    fun `a subscription names one destination, never a pattern`(
        who: String,
        destination: String,
    ) {
        assertThat(granted(subject(who), SimpMessageType.SUBSCRIBE, destination)).isFalse()
    }

    @ParameterizedTest(name = "{0} may not SUBSCRIBE to {1}")
    @MethodSource("retiredSubscriptions")
    fun `the retired destinations are closed`(
        who: String,
        destination: String,
    ) {
        assertThat(granted(subject(who), SimpMessageType.SUBSCRIBE, destination)).isFalse()
    }

    @ParameterizedTest(name = "{0} may not SUBSCRIBE to an unlisted {1}")
    @MethodSource("unlistedSubscriptions")
    fun `a destination the client does not use is closed`(
        who: String,
        destination: String,
    ) {
        assertThat(granted(subject(who), SimpMessageType.SUBSCRIBE, destination)).isFalse()
    }

    /**
     * The STOMP decoder keeps every value of a repeated header, Spring Security
     * reads the first, and the relay forwards them all to Artemis, whose choice
     * depends on the protocol version. No client repeats it, so such a frame is
     * refused rather than trusted to mean what was checked.
     */
    @ParameterizedTest(name = "{0} {1} + {2}")
    @MethodSource("repeatedDestinations")
    fun `a frame with two destinations is refused`(
        command: StompCommand,
        first: String,
        second: String,
    ) {
        val accessor = StompHeaderAccessor.create(command)

        accessor.destination = first
        accessor.addNativeHeader(StompHeaderAccessor.STOMP_DESTINATION_HEADER, second)
        accessor.user = USER_7

        val frame = MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)

        assertThat(manager.authorize({ USER_7 }, frame)?.isGranted == true).isFalse()
    }

    @Test
    fun `the socket's own lifecycle is open to anyone`() {
        for (type in listOf(SimpMessageType.CONNECT, SimpMessageType.HEARTBEAT, SimpMessageType.UNSUBSCRIBE, SimpMessageType.DISCONNECT)) {
            assertThat(granted(GUEST, type, null)).describedAs("%s", type).isTrue()
        }
    }

    @Test
    fun `anything else is refused`() {
        // ACK and NACK arrive as OTHER; nothing here acknowledges messages.
        assertThat(granted(USER_7, SimpMessageType.OTHER, null)).isFalse()
        assertThat(granted(USER_7, SimpMessageType.MESSAGE, null)).isFalse()
        assertThat(granted(USER_7, SimpMessageType.SUBSCRIBE, null)).isFalse()
    }

    /**
     * The same rules in front of a real SimpleBroker, the way the app wires
     * them: the security interceptors on the inbound channel, the broker
     * subscribed behind them. What a refusal means on the wire is that no
     * subscriber ever sees the frame.
     */
    @Nested
    inner class OnTheBroker {
        private val inbound = ExecutorSubscribableChannel()
        private val delivered = mutableListOf<Message<*>>()
        private val outbound =
            object : MessageChannel {
                override fun send(
                    message: Message<*>,
                    timeout: Long,
                ): Boolean = delivered.add(message)
            }
        private val broker = SimpleBrokerMessageHandler(inbound, outbound, ExecutorSubscribableChannel(), listOf("/topic"))

        init {
            inbound.addInterceptor(SecurityContextChannelInterceptor())
            inbound.addInterceptor(AuthorizationChannelInterceptor(manager))
            broker.start()
        }

        @AfterEach
        fun tearDown() {
            broker.stop()
            SecurityContextHolder.clearContext()
        }

        private fun frame(
            type: SimpMessageType,
            destination: String,
            who: Authentication,
            session: String,
            body: String = "",
        ): Message<ByteArray> {
            val accessor = SimpMessageHeaderAccessor.create(type)

            accessor.destination = destination
            accessor.user = who
            accessor.sessionId = session
            accessor.subscriptionId = "sub-$session"

            return MessageBuilder.createMessage(body.toByteArray(), accessor.messageHeaders)
        }

        /** SimpleBroker delivers only to a session it saw CONNECT. */
        private fun connect(
            session: String,
            who: Authentication,
        ) {
            val accessor = SimpMessageHeaderAccessor.create(SimpMessageType.CONNECT)

            accessor.user = who
            accessor.sessionId = session
            accessor.setHeader(SimpMessageHeaderAccessor.HEART_BEAT_HEADER, longArrayOf(0, 0))
            inbound.send(MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders))
        }

        private fun deliveredTo(session: String) =
            delivered.filter {
                SimpMessageHeaderAccessor.getMessageType(it.headers) == SimpMessageType.MESSAGE &&
                    SimpMessageHeaderAccessor.getSessionId(it.headers) == session
            }

        @Test
        fun `a client's publication never reaches the board`() {
            connect("watcher", GUEST)
            inbound.send(frame(SimpMessageType.SUBSCRIBE, "/topic/game/g1", GUEST, session = "watcher"))

            for (sender in listOf(GUEST, USER_7)) {
                assertThatThrownBy {
                    inbound.send(frame(SimpMessageType.MESSAGE, "/topic/game/g1", sender, session = "sender", body = "eg523-marker"))
                }.isInstanceOf(MessageDeliveryException::class.java)
            }

            assertThat(deliveredTo("watcher")).isEmpty()
        }

        @Test
        fun `a pattern subscription is refused and hears nothing`() {
            connect("other", USER_7)
            assertThatThrownBy {
                inbound.send(frame(SimpMessageType.SUBSCRIBE, "/topic/**", USER_7, session = "other"))
            }.isInstanceOf(MessageDeliveryException::class.java)

            // The server's own publication to user 8, the way brokerChannel
            // delivers it: straight to the broker, past the client rules.
            broker.handleMessage(frame(SimpMessageType.MESSAGE, "/topic/user/8/running", USER_8, session = "server", body = "eg523-marker"))

            assertThat(deliveredTo("other")).isEmpty()
        }

        @Test
        fun `a user still hears their own topic`() {
            connect("owner", USER_8)
            inbound.send(frame(SimpMessageType.SUBSCRIBE, "/topic/user/8/running", USER_8, session = "owner"))
            broker.handleMessage(frame(SimpMessageType.MESSAGE, "/topic/user/8/running", USER_8, session = "server", body = "eg523-marker"))

            assertThat(deliveredTo("owner")).hasSize(1)
        }
    }

    companion object {
        private val GUEST: Authentication =
            AnonymousAuthenticationToken("key", "anonymousUser", listOf(SimpleGrantedAuthority(UserRole.ANONYMOUS.name)))
        private val USER_7 = signedIn(7, UserRole.USER)
        private val USER_8 = signedIn(8, UserRole.USER)
        private val ADMIN_7 = signedIn(7, UserRole.USER, UserRole.ADMIN)
        private val SERVICE_7 = signedIn(7, UserRole.USER, UserRole.SERVICE)

        private val SUBJECTS = mapOf("guest" to GUEST, "user" to USER_7, "admin" to ADMIN_7, "service" to SERVICE_7)

        private fun subject(name: String): Authentication = SUBJECTS.getValue(name)

        private fun signedIn(
            id: Long,
            vararg roles: UserRole,
        ): Authentication {
            val principal = UserPrincipal(User(id = id, email = "u$id@pc2e.local", nickname = "u$id", roles = roles.toList()))

            return UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
        }

        private fun message(
            type: SimpMessageType,
            destination: String?,
            who: Authentication,
        ): Message<ByteArray> {
            val accessor = SimpMessageHeaderAccessor.create(type)

            accessor.destination = destination
            accessor.user = who

            return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
        }

        private fun everyone(destinations: List<String>): List<Arguments> =
            SUBJECTS.keys.flatMap { who -> destinations.map { Arguments.of(who, it) } }

        private fun withErrors(destinations: List<String>) = destinations.flatMap { listOf(it, "$it/errors") }

        /** Where the client sends: the six command and chat destinations. */
        private val APP =
            listOf(
                "/app/game/g1/move",
                "/app/game/g1/interaction",
                "/app/game/g1/chat",
                "/app/game/g1/chat/spectators",
                "/app/tournament/t1/chat",
                "/app/conversation/3/chat",
            )

        /** What the client follows without signing in, companions included. */
        private val PUBLIC =
            withErrors(
                listOf(
                    "/topic/game/g1",
                    "/topic/game/g1/chat",
                    "/topic/game/g1/chat/spectators",
                    "/topic/game/g1/presence",
                    "/topic/game/g1/spectators",
                    "/topic/games/live",
                    "/topic/games/live/pulse",
                    "/topic/players/presence",
                    "/topic/lobby",
                    "/topic/lobby/filter/3f2b8c1e-6a4d-4e2f-9b7a-1c5d8e0f2a6b",
                    "/topic/tournament/t1",
                    "/topic/tournament/t1/chat",
                    "/topic/tournament/t1/reactions",
                    // The crowd's "Who wins?" tallies (EG-870).
                    "/topic/tournament/t1/votes",
                ),
            )

        /** User 7's own topics, as the client and the server name them. */
        private val OWN =
            withErrors(
                listOf(
                    "/topic/user/7/running",
                    "/topic/user/7/notifications",
                    "/topic/user/7/matchmaking",
                    "/topic/user/7/tournament",
                    "/topic/user/7/puzzle",
                    "/topic/user/7/conversation/3",
                    "/topic/user/7/game",
                    "/topic/user/7/chat",
                    "/topic/user/7/missions",
                ),
            )

        @JvmStatic
        fun brokerDestinations(): List<Arguments> =
            everyone(
                listOf(
                    "/topic/game/g1",
                    "/topic/game/g1/chat",
                    "/topic/lobby",
                    "/topic/tournament/t1",
                    "/topic/user/7/running",
                    "/topic/user/7/game/errors",
                    // The broker takes any destination that merely starts
                    // with "/topic", slash or not.
                    "/topicgame/g1",
                    "/user/queue/errors",
                    "/topic/notification",
                    "/topic/event",
                ),
            )

        @JvmStatic
        fun appDestinations(): List<Arguments> = listOf("user", "admin", "service").flatMap { who -> APP.map { Arguments.of(who, it) } }

        @JvmStatic
        fun guestRefusedSends(): List<String> = APP + listOf("/app/connect", "/app/message/event")

        @JvmStatic
        fun publicSubscriptions(): List<Arguments> = everyone(PUBLIC)

        @JvmStatic
        fun puzzleSubscriptions(): List<String> = withErrors(listOf("/topic/puzzle/session/s1"))

        @JvmStatic
        fun ownSubscriptions(): List<String> = OWN

        @JvmStatic
        fun repeatedDestinations(): List<Arguments> =
            listOf(
                Arguments.of(StompCommand.SUBSCRIBE, "/topic/game/g1", "/topic/game/g2"),
                Arguments.of(StompCommand.SEND, "/app/game/g1/move", "/topic/game/g1"),
            )

        @JvmStatic
        fun patternSubscriptions(): List<Arguments> =
            everyone(
                listOf(
                    // AntPathMatcher (SimpleBroker) patterns
                    "/topic/user/*/running",
                    "/topic/user/**",
                    "/topic/user/?/running",
                    "/topic/user/{id}/running",
                    "/topic/**",
                    // Artemis address wildcards, behind the relay
                    "/topic/#",
                    "/topic/*",
                    "/topic/user/#",
                    // inside a public subtree too
                    "/topic/game/*",
                    "/topic/game/#",
                    "/topic/game/g1/**",
                ),
            )

        @JvmStatic
        fun retiredSubscriptions(): List<Arguments> =
            everyone(
                listOf(
                    "/topic/notification",
                    "/topic/event",
                    "/user/queue/errors",
                    "/topic/message/chat/private/u7@pc2e.local",
                    "/topic/message/chat/private/u7",
                ),
            )

        @JvmStatic
        fun unlistedSubscriptions(): List<Arguments> =
            everyone(
                listOf(
                    "/topicgame/g1",
                    "/topic/admin",
                    "/app/game/g1/move",
                    "/queue/x",
                ),
            )
    }
}
