package com.playchess2earn.chess.livekit

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.storage.S3Properties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.FileSystemResource
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A LiveKit that takes the connection and never answers gives up within the
 * read timeout (EG-524).
 *
 * The SDK builds its clients on OkHttp's defaults: ten seconds to connect and
 * ten per read, three attempts with backoff, so one call against a hung server
 * held its thread for half a minute. That thread was the one that had to
 * publish the round's START frame, against a 30 s first-move deadline. Now
 * every attempt is bounded by `livekit.connect-timeout` and
 * `livekit.read-timeout`.
 */
class LiveKitCallTimeoutTest {
    private val server = HungServer()

    @AfterEach
    fun stopServer() {
        server.close()
    }

    @Test
    fun `a room call to a LiveKit that never answers gives up after the read timeout`() {
        val service = serviceAgainst(server)

        assertGivesUpWithinTheReadTimeout { service.createRoomForGame("g1") }
    }

    @Test
    fun `a recording call to a LiveKit that never answers gives up after the read timeout`() {
        val service = serviceAgainst(server)

        assertGivesUpWithinTheReadTimeout { service.stopRecording("EG_1") }
    }

    @Test
    fun `with nothing set, two seconds to connect and five for each read`() {
        bound().run { context ->
            val props = context.getBean(LiveKitProperties::class.java)

            assertThat(props.connectTimeout).isEqualTo(Duration.ofSeconds(2))
            assertThat(props.readTimeout).isEqualTo(Duration.ofSeconds(5))
        }
    }

    @Test
    fun `each timeout is set from its environment variable`() {
        bound()
            .withInitializer { context ->
                context.environment.propertySources.addFirst(
                    SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        mapOf("LIVEKIT_CONNECT_TIMEOUT" to "PT1S", "LIVEKIT_READ_TIMEOUT" to "PT3S"),
                    ),
                )
            }.run { context ->
                val props = context.getBean(LiveKitProperties::class.java)

                assertThat(props.connectTimeout).isEqualTo(Duration.ofSeconds(1))
                assertThat(props.readTimeout).isEqualTo(Duration.ofSeconds(3))
            }
    }

    @Test
    fun `docker-compose yml passes each of them to the app`() {
        val compose = File("docker-compose.yml").readLines().map { it.trim() }

        assertThat(compose).contains("- LIVEKIT_CONNECT_TIMEOUT", "- LIVEKIT_READ_TIMEOUT")
    }

    private fun assertGivesUpWithinTheReadTimeout(call: () -> Unit) {
        val started = System.nanoTime()

        assertTimeoutPreemptively(GIVE_UP_BY, {
            assertThatThrownBy { call() }.isInstanceOf(LiveKitException::class.java)
        }, "a hung call still held its thread after $GIVE_UP_BY")

        assertThat(Duration.ofNanos(System.nanoTime() - started))
            .`as`("it gave up on the read, not on something quicker")
            .isGreaterThanOrEqualTo(READ_TIMEOUT)
        assertThat(server.accepted()).`as`("connections LiveKit took").isEqualTo(1)
    }

    private fun serviceAgainst(server: HungServer): LiveKitService {
        val props =
            LiveKitProperties(
                url = "http://127.0.0.1:${server.port}",
                key = "devkey",
                secret = "devsecret-for-the-livekit-timeout-test",
                maxRetries = 0,
                connectTimeout = Duration.ofSeconds(1),
                readTimeout = READ_TIMEOUT,
            )
        val config = LiveKitConfig(props)

        return LiveKitService(
            liveKitProps = props,
            s3Props = mock(S3Properties::class.java),
            roomServiceClient = config.roomServiceClient(),
            egressServiceClient = config.egressServiceClient(),
            gameRepository = mock(GameRepository::class.java),
            objectMapper = ObjectMapper(),
        )
    }

    private fun bound() =
        ApplicationContextRunner()
            .withUserConfiguration(Registration::class.java)
            .withInitializer { context ->
                YamlPropertySourceLoader()
                    .load("application.yml", FileSystemResource(File(MAIN_RESOURCES, "application.yml")))
                    .forEach { context.environment.propertySources.addLast(it) }
            }

    @Configuration
    @EnableConfigurationProperties(LiveKitProperties::class)
    class Registration

    /** Takes every connection and never says a word, as a wedged LiveKit does. */
    private class HungServer : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val held = CopyOnWriteArrayList<Socket>()

        val port: Int = socket.localPort

        init {
            thread(isDaemon = true, name = "hung-livekit") {
                while (!socket.isClosed) {
                    runCatching { held.add(socket.accept()) }
                }
            }
        }

        fun accepted(): Int = held.size

        override fun close() {
            socket.close()
            held.forEach { it.close() }
        }
    }

    private companion object {
        val READ_TIMEOUT: Duration = Duration.ofMillis(300)

        /** Well past the read timeout; well short of OkHttp's own ten seconds. */
        val GIVE_UP_BY: Duration = Duration.ofSeconds(3)

        // Read from the source tree: on the test classpath `application.yml` is
        // src/test/resources' copy, which replaces this one instead of merging.
        val MAIN_RESOURCES = File("src/main/resources")
    }
}
