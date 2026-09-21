package com.playchess2earn.chess.backfill

import org.springframework.boot.info.BuildProperties
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Writes the record of a run in its own transaction, so that a repair whose
 * write rolled back still leaves the row that says it failed — the one
 * moment the record matters most.
 */
@Service
class BackfillJournal(
    private val repository: BackfillRunRepository,
    private val properties: BackfillProperties,
    private val buildProperties: BuildProperties?,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun record(
        runner: String,
        mode: BackfillMode,
        status: BackfillRunStatus,
        startedAt: Instant,
        examined: Int,
        changes: List<Change>,
        error: String? = null,
    ) {
        val saved =
            repository.save(
                BackfillRun(
                    runner = runner,
                    mode = mode,
                    status = status,
                    startedAt = startedAt,
                    finishedAt = Instant.now(),
                    examined = examined,
                    changed = changes.size,
                    changes = changes.take(properties.journalLimit),
                    error = error,
                    buildVersion = buildProperties?.version,
                ),
            )

        check(saved.id != null) { "journal row for $runner was not assigned an id" }
    }
}
