package com.playchess2earn.chess.shared.event

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.web.pushesOver
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.messaging.simp.broker.BrokerAvailabilityEvent
import org.springframework.modulith.events.EventPublication
import org.springframework.modulith.events.IncompleteEventPublications
import org.springframework.modulith.events.core.PublicationTargetIdentifier
import org.springframework.modulith.events.core.TargetEventPublication
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.web.server.ResponseStatusException
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Predicate

/**
 * Incomplete event publications are resubmitted by a job, on one replica at a
 * time, and only what is safe to run again (EG-510).
 *
 * Modulith's own replay ran at every boot: everything incomplete, whatever its
 * age, before the STOMP relay was up, and for good. The job here waits for the
 * application and the broker, leaves alone what the other replica may still
 * be running, hands the async pool a bounded batch, and stops at the fifth
 * failed resubmission (the owner's decision, 2026-10-09): the row stays, for
 * an admin to read and delete, with one WARN and a counter.
 *
 * Against Postgres, because the bookkeeping is SQL: `event_publication` as V1
 * makes it, the attempts as V131 makes them. Modulith's side is [TableOutbox],
 * which does what its multicaster does with a filter -- reads the incomplete
 * rows oldest first, asks the filter about each and dispatches the ones it
 * passes -- and records the dispatch instead of running a listener. A listener
 * that fails leaves its row; one that succeeds deletes it, as `completion-mode:
 * DELETE` does.
 */
class EventPublicationResubmissionTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var jdbc: JdbcTemplate

    private val clock = MutableClock(Instant.parse("2026-10-09T10:00:00Z"))
    private val registry = SimpleMeterRegistry()
    private val pushes = pushesOver(mock(SimpMessagingTemplate::class.java))
    private val pool = executor(maxPoolSize = 10, queueCapacity = 25)
    private val gameStartPool = executor(maxPoolSize = 4, queueCapacity = 1000)
    private val properties = EventResubmissionProperties(olderThan = Duration.ofMinutes(5), batch = 20, maxAttempts = 5)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(EventPublicationResubmission::class.java) as Logger

    private lateinit var outbox: TableOutbox
    private lateinit var attempts: EventPublicationAttempts

    @BeforeEach
    fun setUp() {
        ResourceDatabasePopulator(
            ClassPathResource("db/migration/V1__create_event_publication.sql"),
            ClassPathResource("db/migration/V131__event_publication_attempts.sql"),
        ).execute(jdbc.dataSource!!)

        outbox = TableOutbox(jdbc)
        attempts = EventPublicationAttempts(NamedParameterJdbcTemplate(jdbc))

        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
        pool.shutdown()
        gameStartPool.shutdown()
    }

    @Test
    fun `a publication older than the threshold is resubmitted, a younger one is left alone`() {
        val old = publish(age = Duration.ofMinutes(6))
        publish(age = Duration.ofMinutes(4))

        running().resubmit()

        assertThat(outbox.resubmitted).containsExactly(old)
    }

    @Test
    fun `the younger one is resubmitted once it is past the threshold`() {
        publish(age = Duration.ofMinutes(6))
        val young = publish(age = Duration.ofMinutes(4))
        val job = running()

        job.resubmit()
        outbox.resubmitted.clear()
        clock.advance(Duration.ofMinutes(2))
        job.resubmit()

        assertThat(outbox.resubmitted).containsExactly(young)
    }

    @Test
    fun `while the broker is away nothing is resubmitted, and the first pass after it is back does`() {
        val old = publish(age = Duration.ofMinutes(6))
        val job = running()

        pushes.onBrokerAvailability(BrokerAvailabilityEvent(false, this))
        job.resubmit()

        assertThat(outbox.resubmitted).isEmpty()

        pushes.onBrokerAvailability(BrokerAvailabilityEvent(true, this))
        job.resubmit()

        assertThat(outbox.resubmitted).containsExactly(old)
    }

    @Test
    fun `before the application is ready nothing is resubmitted`() {
        publish(age = Duration.ofMinutes(6))
        pushes.onBrokerAvailability(BrokerAvailabilityEvent(true, this))

        resubmission().resubmit()

        assertThat(outbox.resubmitted).isEmpty()
    }

    @Test
    fun `a publication is not resubmitted again while its last resubmission may still be running`() {
        val old = publish(age = Duration.ofMinutes(6))
        val job = running()

        job.resubmit()
        clock.advance(Duration.ofMinutes(4))
        job.resubmit()

        assertThat(outbox.resubmitted).containsExactly(old)

        clock.advance(Duration.ofMinutes(1))
        job.resubmit()

        assertThat(outbox.resubmitted).containsExactly(old, old)
    }

    @Test
    fun `two replicas passing at the same moment resubmit a publication once`() {
        val old = publish(age = Duration.ofMinutes(6))

        // ShedLock does not promise one pass per period (EG-530): each replica's
        // job has its own memory, and only the database is shared.
        running().resubmit()
        running().resubmit()

        assertThat(outbox.resubmitted).containsExactly(old)
    }

    @Test
    fun `a publication that failed five resubmissions is not resubmitted again, with one WARN and the dead counter`() {
        val failing = publish(age = Duration.ofMinutes(6))
        val job = running()

        repeat(5) {
            job.resubmit()
            clock.advance(Duration.ofMinutes(5))
        }

        assertThat(outbox.resubmitted).hasSize(5)

        job.resubmit()
        clock.advance(Duration.ofMinutes(5))
        job.resubmit()

        assertThat(outbox.resubmitted).hasSize(5)
        assertThat(dead(LISTENER_SHORT)).isEqualTo(1.0)
        assertThat(warnings()).hasSize(1).allSatisfy { assertThat(it).contains(failing.toString(), LISTENER_SHORT) }
        assertThat(rowExists(failing)).`as`("a dead publication stays for an admin to read").isTrue()
    }

    @Test
    fun `a publication that succeeds on a resubmission leaves no attempts behind`() {
        val old = publish(age = Duration.ofMinutes(6))
        val job = running()

        job.resubmit()
        complete(old)
        clock.advance(Duration.ofMinutes(1))
        job.resubmit()

        assertThat(jdbc.queryForObject("select count(*) from event_publication_attempts", Int::class.java)).isZero()
    }

    @Test
    fun `a pass resubmits at most a batch, oldest first, and the next pass the rest`() {
        val first = publish(age = Duration.ofMinutes(9))
        val second = publish(age = Duration.ofMinutes(8))
        val third = publish(age = Duration.ofMinutes(7))
        val job = running(properties.copy(batch = 2))

        job.resubmit()

        assertThat(outbox.resubmitted).containsExactly(first, second)

        clock.advance(Duration.ofMinutes(1))
        job.resubmit()

        assertThat(outbox.resubmitted).containsExactly(first, second, third)
    }

    @Test
    fun `a pass hands the async pool no more than it has room for`() {
        publish(age = Duration.ofMinutes(6), event = GAME_READY_NOTICE)
        val busy = executor(maxPoolSize = 1, queueCapacity = 0)
        val release = CountDownLatch(1)

        try {
            busy.execute { release.await(10, TimeUnit.SECONDS) }

            running(pool = busy).resubmit()

            assertThat(outbox.resubmitted).isEmpty()
        } finally {
            release.countDown()
            busy.shutdown()
        }
    }

    @Test
    fun `a game start is resubmitted while the game-start pool has room, however full the shared pool is`() {
        // A game start runs on a pool of its own (EG-525): the shared pool's
        // room says nothing about whether it would be taken.
        val start = publish(age = Duration.ofMinutes(7))
        val notice = publish(age = Duration.ofMinutes(6), event = GAME_READY_NOTICE)

        whileFull { shared -> running(pool = shared).resubmit() }

        assertThat(outbox.resubmitted).`as`("resubmitted").containsExactly(start)
        assertThat(rowExists(notice)).`as`("the notice, left for a pass with room").isTrue()
    }

    @Test
    fun `a game start waits while the game-start pool is full, however much room the shared pool has`() {
        // Handed over anyway, it would be refused, and the whole pass with it.
        val start = publish(age = Duration.ofMinutes(7))
        val notice = publish(age = Duration.ofMinutes(6), event = GAME_READY_NOTICE)

        whileFull { gameStart -> running(gameStartPool = gameStart).resubmit() }

        assertThat(outbox.resubmitted).`as`("resubmitted").containsExactly(notice)
        assertThat(rowExists(start)).`as`("the start, left for a pass with room").isTrue()
    }

    @Test
    fun `a push older than the threshold is dropped, never resubmitted, with a WARN`() {
        // A frame is worth something only when it is sent (EG-509): resubmitted,
        // a game frame minutes old would show the table a board it has left.
        val frame = publish(age = Duration.ofMinutes(6), event = PUSH)
        val ownFrame = publish(age = Duration.ofMinutes(7), event = PUSH_TO_USER)
        val young = publish(age = Duration.ofMinutes(1), event = PUSH)

        running().resubmit()

        assertThat(outbox.resubmitted).isEmpty()
        assertThat(rowExists(frame)).isFalse()
        assertThat(rowExists(ownFrame)).isFalse()
        assertThat(rowExists(young)).`as`("a push that may still be on its way is left alone").isTrue()
        assertThat(warnings()).singleElement().asString().contains("2")
    }

    @Test
    fun `an admin reads the dead publications and deletes one, but never a live one`() {
        val failing = publish(age = Duration.ofMinutes(6))
        val job = running()

        repeat(6) {
            job.resubmit()
            clock.advance(Duration.ofMinutes(5))
        }

        val live = publish(age = Duration.ofMinutes(6))
        val controller = AdminEventPublicationController(attempts)

        assertThat(controller.dead()).singleElement().satisfies({ dead ->
            assertThat(dead.id).isEqualTo(failing.toString())
            assertThat(dead.listener).isEqualTo(LISTENER)
            assertThat(dead.attempts).isEqualTo(5)
            assertThat(dead.event).isEqualTo("""{"lobbyGameId":"$failing"}""")
        })

        val refused = catchThrowableOfType(ResponseStatusException::class.java) { controller.delete(live) }

        assertThat(refused.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(rowExists(live)).isTrue()

        controller.delete(failing)

        assertThat(rowExists(failing)).isFalse()
        assertThat(controller.dead()).isEmpty()
    }

    /** A job past `ApplicationReadyEvent`, with the broker up. */
    private fun running(
        properties: EventResubmissionProperties = this.properties,
        pool: ThreadPoolTaskExecutor = this.pool,
        gameStartPool: ThreadPoolTaskExecutor = this.gameStartPool,
    ): EventPublicationResubmission {
        pushes.onBrokerAvailability(BrokerAvailabilityEvent(true, this))

        return resubmission(properties, pool, gameStartPool).also { it.onApplicationReady() }
    }

    private fun resubmission(
        properties: EventResubmissionProperties = this.properties,
        pool: ThreadPoolTaskExecutor = this.pool,
        gameStartPool: ThreadPoolTaskExecutor = this.gameStartPool,
    ) = EventPublicationResubmission(
        outbox,
        attempts,
        pushes,
        mapOf("asyncExecutor" to pool, "gameStartExecutor" to gameStartPool),
        properties,
        registry,
        clock,
    )

    /** Runs [pass] with a pool that has no room: its one thread busy, nothing may wait. */
    private fun whileFull(pass: (ThreadPoolTaskExecutor) -> Unit) {
        val busy = executor(maxPoolSize = 1, queueCapacity = 0)
        val release = CountDownLatch(1)

        try {
            busy.execute { release.await(10, TimeUnit.SECONDS) }

            pass(busy)
        } finally {
            release.countDown()
            busy.shutdown()
        }
    }

    private fun publish(
        age: Duration,
        event: Published = LOBBY_READY,
    ): UUID =
        UUID.randomUUID().also { id ->
            jdbc.update(
                """
                insert into event_publication (id, listener_id, event_type, serialized_event, publication_date)
                values (?, ?, ?, ?, ?)
                """.trimIndent(),
                id,
                event.listener,
                event.type.name,
                """{"lobbyGameId":"$id"}""",
                Timestamp.from(clock.instant().minus(age)),
            )
        }

    /** What a row holds: the event's class and the listener it is for. */
    data class Published(
        val type: Class<*>,
        val listener: String,
    )

    /** What `completion-mode: DELETE` does when a listener returns. */
    private fun complete(id: UUID) {
        jdbc.update("delete from event_publication where id = ?", id)
    }

    private fun rowExists(id: UUID) = jdbc.queryForObject("select count(*) from event_publication where id = ?", Int::class.java, id) == 1

    private fun dead(listener: String) =
        registry
            .find("pc2e.event.publication.dead")
            .tag("listener", listener)
            .counter()
            ?.count() ?: 0.0

    private fun warnings() = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    private fun executor(
        maxPoolSize: Int,
        queueCapacity: Int,
    ) = ThreadPoolTaskExecutor().apply {
        corePoolSize = maxPoolSize
        this.maxPoolSize = maxPoolSize
        this.queueCapacity = queueCapacity
        initialize()
    }

    /**
     * Modulith's resubmission over the real table, minus the listener: what
     * `PersistentApplicationEventMulticaster.resubmitIncompletePublications`
     * does -- the incomplete rows oldest first, the filter asked about each in
     * turn, each one it passes dispatched before the next is asked about.
     */
    class TableOutbox(
        private val jdbc: JdbcTemplate,
    ) : IncompleteEventPublications {
        val resubmitted = mutableListOf<UUID>()

        override fun resubmitIncompletePublications(filter: Predicate<EventPublication>) {
            incomplete().asSequence().filter { filter.test(it) }.forEach { resubmitted.add(it.identifier) }
        }

        override fun resubmitIncompletePublicationsOlderThan(duration: Duration) = error("EG-510 resubmits through a filter only")

        private fun incomplete(): List<EventPublication> =
            jdbc.query(
                """
                select id, listener_id, event_type, serialized_event, publication_date
                  from event_publication where completion_date is null order by publication_date
                """.trimIndent(),
            ) { rs, _ ->
                Row(
                    rs.getObject("id", UUID::class.java),
                    rs.getString("listener_id"),
                    eventOf(rs.getString("event_type"), rs.getString("serialized_event")),
                    rs.getTimestamp("publication_date").toInstant(),
                )
            }

        /** The event as Modulith would deserialize it, as far as the job looks at it. */
        private fun eventOf(
            type: String,
            payload: String,
        ): Any =
            when (type) {
                StompSendEvent::class.java.name -> StompSendEvent("/topic/game/g1", payload)
                StompSendToUserEvent::class.java.name -> StompSendToUserEvent("7", "/notifications", payload)
                else -> payload
            }

        private data class Row(
            val id: UUID,
            val listener: String,
            val payload: Any,
            val publishedAt: Instant,
        ) : TargetEventPublication {
            override fun getIdentifier(): UUID = id

            override fun getTargetIdentifier(): PublicationTargetIdentifier = PublicationTargetIdentifier.of(listener)

            override fun markCompleted(instant: Instant) = error("the job never completes a publication itself")

            override fun getEvent(): Any = payload

            override fun getPublicationDate(): Instant = publishedAt

            override fun getCompletionDate(): Optional<Instant> = Optional.empty()
        }
    }

    private companion object {
        const val LISTENER =
            "com.playchess2earn.chess.game.GameService.onLobbyGameReadyToStart(com.playchess2earn.chess.shared.event.LobbyGameReadyToStartEvent)"
        const val LISTENER_SHORT = "GameService.onLobbyGameReadyToStart"

        val LOBBY_READY = Published(LobbyGameReadyToStartEvent::class.java, LISTENER)
        val GAME_READY_NOTICE =
            Published(
                TournamentGameReadyEvent::class.java,
                "com.playchess2earn.chess.notification.NotificationService.onTournamentGameReady(com.playchess2earn.chess.shared.event.TournamentGameReadyEvent)",
            )
        val PUSH =
            Published(
                StompSendEvent::class.java,
                "com.playchess2earn.chess.shared.event.AfterCommitListener.onStompSend(com.playchess2earn.chess.shared.event.StompSendEvent)",
            )
        val PUSH_TO_USER =
            Published(
                StompSendToUserEvent::class.java,
                "com.playchess2earn.chess.shared.event.AfterCommitListener.onStompSendToUser(com.playchess2earn.chess.shared.event.StompSendToUserEvent)",
            )
    }
}
