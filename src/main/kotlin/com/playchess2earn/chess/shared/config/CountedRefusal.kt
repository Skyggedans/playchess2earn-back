package com.playchess2earn.chess.shared.config

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import java.time.Clock
import java.time.Duration
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.RejectedExecutionHandler
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicLong

/**
 * A full pool refuses a task as it always has, and says so (EG-525).
 *
 * The refusal is still thrown at whoever handed the task over. For a module
 * listener that is the commit that published its event: Spring logs the
 * exception there and goes on, nothing runs, and the event publication stays
 * incomplete for the resubmission job (EG-510). Code that submits a task
 * itself learns it was not taken, as before.
 *
 * What is new is that a refusal shows. They went by as an ERROR per task in
 * the committing thread's log, with nothing to count them by: on the EG-503
 * stand a 30-board arena opening was refused 37 tasks, boards that never got
 * their game. Each refusal is counted in `pc2e_async_rejected_total{executor}`
 * and warned about at most once every [WARN_EVERY] per pool, with the number
 * refused since. No alert, as for dropped pushes (EG-509).
 */
class CountedRefusal(
    private val pool: String,
    private val registry: ObjectProvider<MeterRegistry>,
    private val clock: Clock = Clock.systemUTC(),
) : RejectedExecutionHandler {
    private val log = LoggerFactory.getLogger(CountedRefusal::class.java)

    private val lastWarnedAt = AtomicLong(NEVER)
    private val leftOut = AtomicLong()

    override fun rejectedExecution(
        task: Runnable,
        executor: ThreadPoolExecutor,
    ) {
        registry.ifAvailable {
            Counter
                .builder(REFUSED)
                .description("Tasks an async pool refused because it was full or shutting down")
                .tag("executor", pool)
                .register(it)
                .increment()
        }

        warn(executor)

        throw RejectedExecutionException(
            "$pool refused a task (${executor.queue.size} waiting, ${executor.activeCount} running" +
                "${if (executor.isShutdown) ", shutting down" else ""})",
        )
    }

    private fun warn(executor: ThreadPoolExecutor) {
        val now = clock.millis()
        val last = lastWarnedAt.get()

        // One warning per window across threads: whoever loses the swap counts.
        if ((last != NEVER && now - last < WARN_EVERY.toMillis()) || !lastWarnedAt.compareAndSet(last, now)) {
            leftOut.incrementAndGet()

            return
        }

        log.warn(
            "{} refused a task ({} waiting, {} running{}). {} more refused since the last warning; " +
                "a refused listener's event publication is left for the resubmission job",
            pool,
            executor.queue.size,
            executor.activeCount,
            if (executor.isShutdown) ", shutting down" else "",
            leftOut.getAndSet(0),
        )
    }

    companion object {
        private const val REFUSED = "pc2e.async.rejected"
        private const val NEVER = Long.MIN_VALUE

        /** The longest a pool stays quiet about refusing tasks while it keeps refusing them. */
        val WARN_EVERY: Duration = Duration.ofSeconds(10)
    }
}
