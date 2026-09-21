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
 */
@Component
class BackfillRunner(
    backfills: List<Backfill>,
    private val properties: BackfillProperties,
    private val journal: BackfillJournal,
    transactionManager: PlatformTransactionManager,
) : ApplicationRunner {
    private val backfills = backfills.sortedBy { it.name }
    private val reading = TransactionTemplate(transactionManager).apply { isReadOnly = true }
    private val writing = TransactionTemplate(transactionManager)

    override fun run(args: ApplicationArguments) {
        backfills.forEach(::run)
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
            journal.record(name, mode, BackfillRunStatus.PLANNED, startedAt, plan.examined, plan.changes)

            return
        }

        val applied =
            try {
                requireNotNull(writing.execute { backfill.apply(plan) }) { "$name applied nothing at all" }
            } catch (e: Exception) {
                journal.record(name, mode, BackfillRunStatus.FAILED, startedAt, plan.examined, plan.changes, e.toString())

                throw e
            }

        logDiff(name, "changed", applied)
        journal.record(name, mode, BackfillRunStatus.APPLIED, startedAt, plan.examined, applied)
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
