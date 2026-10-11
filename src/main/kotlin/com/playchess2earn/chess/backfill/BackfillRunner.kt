package com.playchess2earn.chess.backfill

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

/**
 * Runs every [Backfill] at boot, in the mode the configuration gives it, and
 * journals what happened.
 *
 * The repairs used to be `ApplicationRunner`s of their own, each writing
 * whatever it found on every start with a count in the log and no switch. Here
 * the mode is read first ([BackfillMode.OFF] does not even plan), the plan is
 * read before anything is written, a dry run stops there, and an apply runs in
 * one transaction with the record written in another — so a repair that failed
 * still leaves the row that says so, and then fails the boot as it always did.
 * The diff goes to the log too, capped, for the operator watching the start.
 *
 * Both replicas start together on a deploy, so the whole run is held under
 * the cluster's [BackfillLock] (EG-530): the second replica plans only once
 * the first has committed, and finds nothing left to change. One that waits
 * longer than `backfill.lock-wait` skips the repairs and boots on.
 */
@Component
class BackfillRunner(
    backfills: List<Backfill>,
    private val properties: BackfillProperties,
    private val journal: BackfillJournal,
    transactionManager: PlatformTransactionManager,
    private val lock: BackfillLock,
) : ApplicationRunner {
    private val backfills = backfills.sortedBy { it.name }
    private val reading = TransactionTemplate(transactionManager).apply { isReadOnly = true }
    private val writing = TransactionTemplate(transactionManager)

    override fun run(args: ApplicationArguments) {
        val overrides = backfills.map { it.name }.filter { properties.modeFor(it) != BackfillMode.APPLY }

        if (properties.mode != BackfillMode.APPLY || overrides.isNotEmpty()) {
            // Left on a production box by mistake, this also means no service
            // accounts provisioned and no puzzle import — worth one loud line.
            log.warn("Backfills do not all APPLY: default {}, not applying {}", properties.mode, overrides)
        }

        val ran = lock.runHolding(properties.lockWait) { backfills.forEach(::run) }

        if (!ran) {
            // The other replica is running them, or is stuck holding the lock;
            // planning beside it is what the lock is there to stop.
            log.warn("Backfills skipped: another replica held them for {}, so this boot planned nothing", properties.lockWait)
        }
    }

    private fun run(backfill: Backfill) {
        val name = backfill.name
        val mode = properties.modeFor(name)

        if (mode == BackfillMode.OFF) {
            log.info("Backfill {}: off", name)

            return
        }

        val startedAt = Instant.now()
        val plan = requireNotNull(reading.execute { backfill.plan() }) { "$name planned nothing at all" }

        if (plan.changes.isEmpty()) {
            log.info("Backfill {}: nothing to change ({} examined)", name, plan.examined)

            return
        }

        if (mode == BackfillMode.DRY_RUN) {
            logDiff(name, "would change", plan.changes)
            val _ = record(name, mode, BackfillRunStatus.PLANNED, startedAt, plan.examined, plan.changes)

            return
        }

        val applied =
            try {
                requireNotNull(writing.execute { backfill.apply(plan) }) { "$name applied nothing at all" }
            } catch (e: Exception) {
                record(name, mode, BackfillRunStatus.FAILED, startedAt, plan.examined, plan.changes, e.toString())?.let(e::addSuppressed)

                throw e
            }

        logDiff(name, "changed", applied)
        val _ = record(name, mode, BackfillRunStatus.APPLIED, startedAt, plan.examined, applied)
    }

    /**
     * Writes the journal row; a failure to write it is logged and returned, never
     * thrown. The row is the record of the repair, not the repair: a journal that
     * cannot be written must not fail a boot whose data write already committed,
     * and must not replace the exception of a repair that just failed.
     */
    private fun record(
        name: String,
        mode: BackfillMode,
        status: BackfillRunStatus,
        startedAt: Instant,
        examined: Int,
        changes: List<Change>,
        error: String? = null,
    ): Exception? =
        try {
            journal.record(name, mode, status, startedAt, examined, changes, error)

            null
        } catch (e: Exception) {
            log.error("Backfill {}: the journal could not be written ({})", name, status, e)

            e
        }

    private fun logDiff(
        name: String,
        verb: String,
        changes: List<Change>,
    ) {
        log.info("Backfill {}: {} {} row(s)", name, verb, changes.size)
        changes.take(LOG_LIMIT).forEach { log.info("Backfill {} | {} | {}", name, it.key, it.describe()) }

        if (changes.size > LOG_LIMIT) {
            log.info("Backfill {} | … and {} more (the journal has up to {})", name, changes.size - LOG_LIMIT, properties.journalLimit)
        }
    }

    private fun Change.describe(): String =
        (before.keys + after.keys)
            .distinct()
            .joinToString(", ") { field -> "$field: ${before[field]} → ${after[field]}" }

    companion object {
        private const val LOG_LIMIT = 50
        private val log = LoggerFactory.getLogger(BackfillRunner::class.java)
    }
}
