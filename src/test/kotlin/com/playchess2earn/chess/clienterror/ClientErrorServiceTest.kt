package com.playchess2earn.chess.clienterror

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.clienterror.dto.ClientErrorBatchDto
import com.playchess2earn.chess.clienterror.dto.ClientErrorReportDto
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessResourceFailureException
import java.util.Date

/**
 * Intake of one batch: what is logged, counted and stored, and in what order.
 *
 * The order matters more than usual here. The WARN line is the one channel
 * that survives the database being the thing that is broken, so it has to be
 * written before `saveAll` gets a chance to throw — "log after the save
 * succeeds" would be silence exactly when it is needed.
 */
class ClientErrorServiceTest {
    private val repository = mock(ClientErrorRepository::class.java)
    private val limiter = mock(ClientErrorRateLimiter::class.java)
    private val registry = SimpleMeterRegistry()

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(ClientErrorService::class.java) as Logger

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun service(props: ClientErrorProperties = ClientErrorProperties()) = ClientErrorService(repository, limiter, props, registry)

    private fun report(
        kind: String = "FLUTTER",
        message: String = "Bad state: no element",
        fingerprint: String? = "deadbeef",
        source: String = "widgets library",
    ) = ClientErrorReportDto(
        kind = kind,
        message = message,
        errorType = "StateError",
        stackTrace = "#0 main (main.dart:1:1)",
        source = source,
        route = "/game/:id",
        fingerprint = fingerprint,
        occurredAt = 1_700_000_000_000,
    )

    private fun batch(vararg reports: ClientErrorReportDto) =
        ClientErrorBatchDto(reports = reports.toList(), buildId = "abc123", platform = "web")

    private val context = ReportContext(userId = 7L, ip = "203.0.113.1", userAgent = "Mozilla/5.0")

    private fun captureSaved(): List<ClientError> {
        @Suppress("UNCHECKED_CAST")
        val saved = ArgumentCaptor.forClass(List::class.java) as ArgumentCaptor<List<ClientError>>

        verify(repository).saveAll(nn(saved.capture()))

        return saved.value
    }

    private fun warnings() = appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }

    private fun recorded(kind: String) = registry.counter("pc2e.client.errors", "kind", kind, "outcome", "recorded").count()

    private fun dropped() = registry.counter("pc2e.client.errors", "kind", "batch", "outcome", "dropped").count()

    @BeforeEach
    fun setUp() {
        appender.start()
        logger.addAppender(appender)

        given(limiter.allow(nn(anyString()), anyInt())).willReturn(true)
        given(repository.saveAll(nn(any<List<ClientError>>()))).willAnswer { it.arguments[0] }
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
    }

    @Test
    fun `a report is stored with what the client sent and what the server verified`() {
        service().record(batch(report()), context)

        val saved = captureSaved().single()

        assertThat(saved.kind).isEqualTo("FLUTTER")
        assertThat(saved.message).isEqualTo("Bad state: no element")
        assertThat(saved.errorType).isEqualTo("StateError")
        assertThat(saved.stackTrace).isEqualTo("#0 main (main.dart:1:1)")
        assertThat(saved.fingerprint).isEqualTo("deadbeef")
        assertThat(saved.route).isEqualTo("/game/:id")
        assertThat(saved.buildId).isEqualTo("abc123")
        assertThat(saved.platform).isEqualTo("web")
        assertThat(saved.userId).isEqualTo(7L)
        assertThat(saved.ipAddress).isEqualTo("203.0.113.1")
        assertThat(saved.userAgent).isEqualTo("Mozilla/5.0")
        assertThat(saved.occurredAt).isEqualTo(Date(1_700_000_000_000))
    }

    @Test
    fun `a kind the server does not know is stored as OTHER`() {
        // The counter's tag set stays closed whatever a client invents, and
        // the row still lands rather than being refused.
        service().record(batch(report(kind = "bootloader")), context)

        assertThat(captureSaved().single().kind).isEqualTo("OTHER")
        assertThat(recorded("OTHER")).isEqualTo(1.0)
    }

    @Test
    fun `a failure before Dart ran is stored as BOOT`() {
        // The one kind no Dart hook can ever report: a 404 on main.dart.js, a
        // CanvasKit that would not load. Filed as OTHER it would sit in the
        // same bucket as a typo'd kind and be impossible to alert on.
        service().record(batch(report(kind = "BOOT")), context)

        assertThat(captureSaved().single().kind).isEqualTo("BOOT")
        assertThat(recorded("BOOT")).isEqualTo(1.0)
    }

    @Test
    fun `a known kind is accepted in any case`() {
        service().record(batch(report(kind = "network")), context)

        assertThat(captureSaved().single().kind).isEqualTo("NETWORK")
    }

    @Test
    fun `a report without a fingerprint gets one from its kind and first line`() {
        // The column is NOT NULL and the summary groups on it; a client that
        // sends none must still land somewhere sensible and stable.
        service().record(batch(report(fingerprint = null), report(fingerprint = null)), context)

        val saved = captureSaved()

        assertThat(saved[0].fingerprint).hasSize(8).matches("[0-9a-f]{8}")
        assertThat(saved[1].fingerprint).isEqualTo(saved[0].fingerprint)
    }

    @Test
    fun `switched off, nothing is logged, counted or stored`() {
        service(ClientErrorProperties(enabled = false)).record(batch(report()), context)

        verifyNoInteractions(repository, limiter)
        assertThat(warnings()).isEmpty()
        assertThat(recorded("FLUTTER")).isZero()
    }

    @Test
    fun `a batch past the budget is dropped and counted as dropped`() {
        given(limiter.allow(nn(anyString()), anyInt())).willReturn(false)

        service().record(batch(report(), report()), context)

        verify(repository, never()).saveAll(nn(any<List<ClientError>>()))
        assertThat(dropped()).isEqualTo(1.0)
        assertThat(recorded("FLUTTER")).isZero()
        assertThat(warnings()).isEmpty()
    }

    @Test
    fun `the budget is charged to the principal when there is one`() {
        service().record(batch(report(), report(), report()), context)

        verify(limiter).allow("u:7", 3)
    }

    @Test
    fun `an anonymous batch is charged to the address, or to unknown without one`() {
        service().record(batch(report()), ReportContext(userId = null, ip = "203.0.113.1", userAgent = null))
        service().record(batch(report()), ReportContext(userId = null, ip = null, userAgent = null))

        verify(limiter).allow("ip:203.0.113.1", 1)
        verify(limiter).allow("ip:unknown", 1)
    }

    @Test
    fun `every recorded report is counted under its kind`() {
        service().record(batch(report(kind = "FLUTTER"), report(kind = "FLUTTER"), report(kind = "NETWORK")), context)

        assertThat(recorded("FLUTTER")).isEqualTo(2.0)
        assertThat(recorded("NETWORK")).isEqualTo(1.0)
        assertThat(recorded("PROVIDER")).isZero()
    }

    @Test
    @GameRule("GR-FRAME-02")
    fun `a board desync report is counted on its own series`() {
        // The client's board disagreeing with the server's frame is the one
        // client error worth an alert on its own: it is the class of defect
        // that locked up 9je9uqI5. The report comes as REALTIME from the
        // `game:frames` source; that pair, and only that pair, is the signal.
        service().record(
            batch(
                report(kind = "REALTIME", message = "board desync after short frame, repaired", source = "game:frames"),
                report(kind = "realtime", message = "board desync after full frame, snapshot requested", source = "game:frames"),
                report(kind = "REALTIME", message = "closed", source = "stomp"),
                report(kind = "FLUTTER", message = "board desync", source = "game:frames"),
            ),
            context,
        )

        assertThat(registry.counter("pc2e.game.desync").count()).isEqualTo(2.0)
        assertThat(recorded("REALTIME")).isEqualTo(3.0)
    }

    @Test
    fun `the desync series exists at zero before the first report`() {
        service()

        assertThat(registry.find("pc2e.game.desync").counter()).isNotNull
        assertThat(registry.counter("pc2e.game.desync").count()).isZero()
    }

    @Test
    fun `every series exists at zero before the first report`() {
        // Prometheus refuses a second registration under the same name with a
        // different tag-key set, and `increase()` has no baseline for a series
        // that appears on its first event. Both are settled at construction.
        service()

        val meters = registry.find("pc2e.client.errors").counters()

        assertThat(meters).hasSize(9)
        assertThat(meters.map { it.id.getTag("kind") to it.id.getTag("outcome") })
            .containsExactlyInAnyOrder(
                "UNCAUGHT" to "recorded",
                "FLUTTER" to "recorded",
                "BOOT" to "recorded",
                "PROVIDER" to "recorded",
                "NETWORK" to "recorded",
                "REALTIME" to "recorded",
                "LOG" to "recorded",
                "OTHER" to "recorded",
                "batch" to "dropped",
            )
        assertThat(
            meters.map {
                it.id.tags
                    .map { tag -> tag.key }
                    .toSet()
            },
        ).containsOnly(setOf("kind", "outcome"))
        assertThat(meters.map { it.count() }).containsOnly(0.0)
    }

    @Test
    fun `the WARN line carries the report and never the stack`() {
        service().record(batch(report()), context)

        val line = warnings().single()

        assertThat(line)
            .contains("kind=FLUTTER")
            .contains("fingerprint=deadbeef")
            .contains("userId=7")
            .contains("build=abc123")
            .contains("route=/game/:id")
            .contains("message=Bad state: no element")
            .doesNotContain("main.dart:1:1")
    }

    @Test
    fun `the WARN line is one line and at most 300 characters of message`() {
        val long = "x".repeat(400) + "\nsecond line"

        service().record(batch(report(message = long)), context)

        val line = warnings().single()

        assertThat(line).doesNotContain("\n")
        assertThat(line).doesNotContain("second line")
        assertThat(line.substringAfter("message=")).hasSize(300)
    }

    @Test
    fun `no client string can break the WARN line or forge another`() {
        // Anonymous callers write into this line. A newline in any of the
        // fields it carries is a second, forged log line (CWE-117) and a
        // broken record for whatever ships the log line by line; an escape
        // sequence colours the console. Every client string is flattened,
        // not only the message.
        val poisoned =
            ClientErrorReportDto(
                kind = "FLUTTER",
                message = "boom",
                source = "widgets[31m library",
                route = "/game/:id\nWARN forged line",
                fingerprint = "dead\r\nbeef",
            )

        service().record(ClientErrorBatchDto(reports = listOf(poisoned), buildId = "abc123", platform = "web"), context)

        val line = warnings().single()

        assertThat(line)
            .doesNotContain("\n", "\r", "", "")
            .contains("route=/game/:id WARN forged line")
            .contains("source=widgets [31m library")
            .contains("build=abc 123")
            .contains("fingerprint=dead beef")
        // The row carries the same fingerprint the line does, so the two can
        // still be matched up.
        assertThat(captureSaved().single().fingerprint).isEqualTo("dead beef")
    }

    @Test
    fun `an occurred-at outside the plausible window is dropped, not stored`() {
        // The value is a raw Long off the wire; `Long.MAX_VALUE` becomes a
        // timestamp Postgres refuses, and since the batch is one transaction
        // that would be a 500 for every report in it — a free way to fill the
        // log with stack traces. A clock that is nonsense is simply not kept;
        // `createdAt` still says when the report arrived.
        val now = System.currentTimeMillis()
        val hour = 60L * 60 * 1000

        service().record(
            batch(
                report().copy(occurredAt = Long.MAX_VALUE),
                report().copy(occurredAt = -1),
                report().copy(occurredAt = now + 48 * hour),
                report().copy(occurredAt = now - hour),
            ),
            context,
        )

        val saved = captureSaved()

        assertThat(saved).hasSize(4)
        assertThat(saved[0].occurredAt).isNull()
        assertThat(saved[1].occurredAt).isNull()
        assertThat(saved[2].occurredAt).isNull()
        assertThat(saved[3].occurredAt).isEqualTo(Date(now - hour))
    }

    @Test
    fun `the WARN line and the counter come before the save, so a database outage still leaves a trace`() {
        given(repository.saveAll(nn(any<List<ClientError>>()))).willThrow(DataAccessResourceFailureException("db down"))

        assertThatThrownBy { service().record(batch(report()), context) }
            .isInstanceOf(DataAccessResourceFailureException::class.java)

        assertThat(warnings()).hasSize(1)
        assertThat(recorded("FLUTTER")).isEqualTo(1.0)
    }

    @Test
    fun `the sweep deletes in batches until a short one`() {
        given(repository.deleteOldestBatch(nn(any(Date::class.java))))
            .willReturn(5000)
            .willReturn(5000)
            .willReturn(12)

        assertThat(service().sweep()).isEqualTo(10_012)

        verify(repository, times(3)).deleteOldestBatch(nn(any(Date::class.java)))
    }

    @Test
    fun `the sweep's cutoff is the retention window ago`() {
        given(repository.deleteOldestBatch(nn(any(Date::class.java)))).willReturn(0)

        val before = System.currentTimeMillis()

        service(ClientErrorProperties(retention = java.time.Duration.ofDays(30))).sweep()

        val cutoff = ArgumentCaptor.forClass(Date::class.java)

        verify(repository).deleteOldestBatch(nn(cutoff.capture()))

        val thirtyDays = 30L * 24 * 60 * 60 * 1000

        assertThat(cutoff.value.time).isBetween(before - thirtyDays - 1000, System.currentTimeMillis() - thirtyDays + 1000)
    }
}
