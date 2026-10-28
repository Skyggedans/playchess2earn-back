package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.clienterror.dto.ClientErrorBatchDto
import com.playchess2earn.chess.clienterror.dto.ClientErrorReportDto
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.Date

/**
 * What the server verified about the caller of one batch. [userId] is the
 * authenticated principal or null — never anything the body claimed.
 */
data class ReportContext(
    val userId: Long?,
    val ip: String?,
    val userAgent: String?,
)

/**
 * Intake and retention of client error reports.
 *
 * Three channels, in a deliberate order: the WARN line first, then the
 * counter, then the row. The log line is the one that survives the database
 * being the thing that is broken, so nothing may throw before it is written.
 *
 * The meter is one name, `pc2e.client.errors`, and always the same two tag
 * keys. Prometheus refuses a second registration under a name with a
 * different key set — and refuses it quietly, as a debug-level log — so a
 * `{kind}` series next to an `{outcome}` series would leave one of them
 * silently missing from every scrape. Every series is registered at zero
 * when the service is built so `increase()` has a baseline before the first
 * event.
 */
@Service
class ClientErrorService(
    private val repository: ClientErrorRepository,
    private val limiter: ClientErrorRateLimiter,
    private val props: ClientErrorProperties,
    registry: MeterRegistry,
) {
    /**
     * Every series there will ever be, registered here and looked up from
     * here. The kind is whitelisted before it reaches the counter, so the
     * lookup cannot miss; and registering once, into a value that is then
     * used, needs nothing from the compiler to be told the value matters.
     */
    private val counters: Map<Pair<String, String>, Counter> =
        ((KINDS + OTHER_KIND).map { it to RECORDED } + (BATCH_KIND to DROPPED)).associateWith { (kind, outcome) ->
            Counter
                .builder(METER)
                .description("Client error reports received, by kind and outcome")
                .tag("kind", kind)
                .tag("outcome", outcome)
                .register(registry)
        }

    /**
     * The client's board disagreeing with the server's frame — the class of
     * defect that locked up 9je9uqI5 — reported as REALTIME from the
     * `game:frames` source. Its own series, because it is the one client
     * error worth an alert by itself, and `source` cannot join the tag set
     * of [METER]: it is free text from the client, and a tag is a series.
     */
    private val desyncs: Counter =
        Counter
            .builder(DESYNC_METER)
            .description("Client boards found out of step with the server's frame")
            .register(registry)

    @Transactional
    fun record(
        batch: ClientErrorBatchDto,
        context: ReportContext,
    ) {
        if (!props.enabled) return

        val key = context.userId?.let { "u:$it" } ?: "ip:${context.ip ?: "unknown"}"

        if (!limiter.allow(key, batch.reports.size)) {
            counter(BATCH_KIND, DROPPED).increment()
            log.debug("Client error batch of {} from {} dropped: over budget", batch.reports.size, key)

            return
        }

        val rows =
            batch.reports.map { report ->
                val kind = normaliseKind(report.kind)
                val fingerprint =
                    report.fingerprint?.let { oneLine(it) }?.takeIf { it.isNotEmpty() }
                        ?: fingerprintOf(kind, report.message)

                // First, and never the stack: this line is the trace that
                // outlives a database outage, and it must stay one line —
                // which is why every client string on it goes through
                // oneLine(), not just the message. An anonymous caller with
                // a newline in `route` would otherwise be writing log lines
                // of its own.
                log.warn(
                    "Client error kind={} fingerprint={} userId={} build={} route={} source={} status={} message={}",
                    kind,
                    fingerprint,
                    context.userId,
                    batch.buildId?.let { oneLine(it) },
                    report.route?.let { oneLine(it) },
                    report.source?.let { oneLine(it) },
                    report.httpStatus,
                    oneLine(report.message, LOG_MESSAGE_CHARS),
                )
                counter(kind, RECORDED).increment()

                if (kind == REALTIME_KIND && report.source == DESYNC_SOURCE) {
                    desyncs.increment()
                }

                toEntity(report, kind, fingerprint, batch, context)
            }

        repository.saveAll(rows)
    }

    /**
     * Deletes everything past the retention window. Returns how many went.
     *
     * Batched, and a read-write transaction: a `@Modifying` delete outside one
     * fails on Postgres, and the schedule's `runCatching` would turn that into
     * a WARN every six hours while the table grew forever.
     */
    @Transactional
    fun sweep(): Int {
        val cutoff = Date.from(Instant.now().minus(props.retention))
        var deleted = 0

        while (true) {
            val batch = repository.deleteOldestBatch(cutoff)

            deleted += batch

            if (batch < SWEEP_BATCH) break
        }

        if (deleted > 0) log.info("Client error retention swept {} reports older than {}", deleted, cutoff)

        return deleted
    }

    private fun toEntity(
        report: ClientErrorReportDto,
        kind: String,
        fingerprint: String,
        batch: ClientErrorBatchDto,
        context: ReportContext,
    ) = ClientError(
        kind = kind,
        message = report.message,
        errorType = report.errorType,
        stackTrace = report.stackTrace,
        fingerprint = fingerprint,
        source = report.source,
        httpMethod = report.httpMethod,
        httpStatus = report.httpStatus,
        route = report.route,
        userId = context.userId,
        buildId = batch.buildId,
        platform = batch.platform,
        userAgent = context.userAgent,
        ipAddress = context.ip,
        occurredAt = plausibleOccurredAt(report.occurredAt),
    )

    /**
     * The client's clock, or null when it is nonsense. The value is a raw
     * Long off the wire, and `Long.MAX_VALUE` is a timestamp Postgres refuses
     * — which, the batch being one transaction, would fail every report in it
     * with a 500 and a stack trace in the log, at the rate budget, for free.
     * The row's `createdAt` says when the report arrived either way.
     */
    private fun plausibleOccurredAt(millis: Long?): Date? =
        millis?.takeIf { it in 0..(System.currentTimeMillis() + OCCURRED_AT_SLACK_MILLIS) }?.let { Date(it) }

    private fun counter(
        kind: String,
        outcome: String,
    ): Counter = counters.getValue(kind to outcome)

    /** The whitelist, or [OTHER_KIND]: the tag set stays closed whatever a client invents. */
    private fun normaliseKind(kind: String): String = kind.trim().uppercase().takeIf { it in KINDS } ?: OTHER_KIND

    /**
     * One line, printable: whitespace runs, control characters and Unicode
     * line separators collapse to a single space, then at most [max] chars.
     */
    private fun oneLine(
        value: String,
        max: Int = value.length,
    ): String = value.replace(UNPRINTABLE, " ").trim().take(max)

    /**
     * The client's own fingerprint, recomputed here for a report that came
     * without one: FNV-1a over `kind|first line`, eight hex characters.
     */
    private fun fingerprintOf(
        kind: String,
        message: String,
    ): String {
        var hash = FNV_OFFSET

        "$kind|${message.lineSequence().first().trim()}".toByteArray().forEach { byte ->
            hash = (hash xor (byte.toInt() and 0xff)) * FNV_PRIME
        }

        return "%08x".format(hash)
    }

    companion object {
        const val METER = "pc2e.client.errors"
        const val DESYNC_METER = "pc2e.game.desync"
        /** `BOOT` is the one no Dart hook can report: the load that never reached `main()`. */
        val KINDS = setOf("UNCAUGHT", "FLUTTER", "PROVIDER", "NETWORK", "REALTIME", "LOG", "BOOT")
        private const val REALTIME_KIND = "REALTIME"

        /** What the client's `CheckBoardAgainstFrameUseCase` reports under. */
        private const val DESYNC_SOURCE = "game:frames"
        const val OTHER_KIND = "OTHER"
        private const val BATCH_KIND = "batch"
        private const val RECORDED = "recorded"
        private const val DROPPED = "dropped"
        private const val SWEEP_BATCH = 5000
        private const val LOG_MESSAGE_CHARS = 300

        /** How far ahead of the server a client clock may claim to be before it is not believed. */
        private const val OCCURRED_AT_SLACK_MILLIS = 24L * 60 * 60 * 1000
        private const val FNV_OFFSET = 0x811c9dc5.toInt()
        private const val FNV_PRIME = 0x01000193
        private val UNPRINTABLE = Regex("""[\s\p{Cc}\p{Zl}\p{Zp}]+""")

        private val log = LoggerFactory.getLogger(ClientErrorService::class.java)
    }
}
