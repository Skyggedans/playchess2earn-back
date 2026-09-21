package com.playchess2earn.chess.backfill

/**
 * How a boot-time repair is allowed to touch the database.
 *
 * [APPLY] writes, as every repair always did — and journals what it wrote.
 * [DRY_RUN] plans, journals the plan and writes nothing: the operator's look
 * before a deploy. [OFF] does not even plan.
 */
enum class BackfillMode { APPLY, DRY_RUN, OFF }

/**
 * One row a repair changes, as a diff the operator can read and revert from:
 * the row's key and the fields before and after. Values are whatever prints —
 * numbers, strings, lists — never a secret.
 */
data class Change(
    val key: String,
    val before: Map<String, Any?>,
    val after: Map<String, Any?>,
)

/** What a repair would do: the changes, and how many rows it looked at to find them. */
data class Plan(
    val changes: List<Change>,
    val examined: Int,
) {
    companion object {
        val NOTHING = Plan(emptyList(), 0)
    }
}

/**
 * A boot-time repair of data: a backfill, a provisioning, an import.
 *
 * Split in two on purpose. [plan] reads and says what would change; [apply]
 * writes it. The split is what makes a dry run possible, and what makes the
 * journal ([BackfillRun]) honest: the "before" is read before anything is
 * written, the "after" is what [apply] reports back. The orchestrator
 * ([BackfillRunner]) owns the mode, the transaction and the journal; a
 * repair owns only its two halves.
 *
 * [name] is the journal's and the override's key
 * (`BACKFILL_RUNNERS_<NAME>=DRY_RUN`), so it is one lowercase word.
 */
interface Backfill {
    val name: String

    fun plan(): Plan

    /** Writes the plan; returns the changes with the `after` each row actually got. */
    fun apply(plan: Plan): List<Change>
}
