package com.playchess2earn.chess.backfill

import com.playchess2earn.chess.backfill.dto.BackfillPlanDto
import com.playchess2earn.chess.backfill.dto.BackfillRunDto
import org.springframework.http.HttpStatus
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * The journal of boot-time repairs, and a dry run on demand. ADMIN-only
 * (`WebSecurityConfig`).
 *
 * The list is what ran and what it did — the last fifty runs, without their
 * row-by-row changes; one run by id carries them. The dry run is the look an
 * operator takes before a deploy on a replica that is already up: the
 * repair's plan against the live database, written nowhere — not to the
 * rows, not to the journal.
 */
@RestController
@RequestMapping("/admin/backfills")
class AdminBackfillController(
    private val repository: BackfillRunRepository,
    backfills: List<Backfill>,
    transactionManager: PlatformTransactionManager,
) {
    private val backfills = backfills.associateBy { it.name }
    private val reading = TransactionTemplate(transactionManager).apply { isReadOnly = true }

    @GetMapping
    fun latest(): List<BackfillRunDto> = repository.findTop50ByOrderByStartedAtDesc().map { it.toDto(withChanges = false) }

    @GetMapping("/{id}")
    fun one(
        @PathVariable id: Long,
    ): BackfillRunDto =
        repository
            .findById(id)
            .orElseThrow { ResponseStatusException(HttpStatus.NOT_FOUND, "No backfill run $id") }
            .toDto(withChanges = true)

    @PostMapping("/{name}/dry-run")
    fun dryRun(
        @PathVariable name: String,
    ): BackfillPlanDto {
        val backfill = backfills[name] ?: throw ResponseStatusException(HttpStatus.NOT_FOUND, "No backfill named $name")
        val plan = requireNotNull(reading.execute { backfill.plan() }) { "$name planned nothing at all" }

        return BackfillPlanDto(runner = name, examined = plan.examined, changed = plan.changes.size, changes = plan.changes)
    }

    private fun BackfillRun.toDto(withChanges: Boolean) =
        BackfillRunDto(
            id = requireNotNull(id) { "a journal row read back without an id" },
            runner = runner,
            mode = mode.name,
            status = status.name,
            startedAt = startedAt.toString(),
            finishedAt = finishedAt.toString(),
            examined = examined,
            changed = changed,
            buildVersion = buildVersion,
            error = error,
            changes = if (withChanges) changes else null,
        )
}
