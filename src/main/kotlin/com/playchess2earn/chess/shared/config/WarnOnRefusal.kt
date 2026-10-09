package com.playchess2earn.chess.shared.config

import org.slf4j.LoggerFactory
import java.util.concurrent.RejectedExecutionHandler
import java.util.concurrent.ThreadPoolExecutor

/**
 * A full pool refuses a task with a WARN rather than an exception (EG-524).
 *
 * The default refusal throws `TaskRejectedException` back at whoever submitted
 * the task, and for an `@Async` after-commit listener that is the publisher:
 * with `fallbackExecution`, the code that published the event outside a
 * transaction -- a rematch's CONFIRM, which would then fail after its round had
 * committed. Nothing runs, so the advisor that marks the event publication
 * complete does not run either: the publication stays incomplete, and the
 * resubmission job (EG-510) runs it again, five minutes or more later.
 */
class WarnOnRefusal(
    private val pool: String,
) : RejectedExecutionHandler {
    private val log = LoggerFactory.getLogger(WarnOnRefusal::class.java)

    override fun rejectedExecution(
        task: Runnable,
        executor: ThreadPoolExecutor,
    ) {
        log.warn(
            "{} refused a task ({} waiting, {} running{}); its event publication is left for the resubmission job",
            pool,
            executor.queue.size,
            executor.activeCount,
            if (executor.isShutdown) ", shutting down" else "",
        )
    }
}
