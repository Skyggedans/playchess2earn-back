package com.playchess2earn.chess.backfill

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant

/** What happened to a run: only planned (a dry run), applied, or failed after planning. */
enum class BackfillRunStatus { PLANNED, APPLIED, FAILED }

/**
 * One run of one repair, as the operator reads it afterwards: what mode it ran
 * in, how many rows it examined and changed, the changes themselves (capped at
 * [BackfillProperties.journalLimit]; [changed] is the true count), the build
 * that ran it, and the error if it failed. A repair used to leave a single log
 * line with a count; this is what lets a wrong repair be seen and reverted.
 */
@Entity
@Table(name = "backfill_runs")
class BackfillRun(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "runner", nullable = false, length = 64)
    val runner: String,
    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, length = 16)
    val mode: BackfillMode,
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    val status: BackfillRunStatus,
    @Column(name = "started_at", nullable = false)
    val startedAt: Instant,
    @Column(name = "finished_at", nullable = false)
    val finishedAt: Instant,
    @Column(name = "examined", nullable = false)
    val examined: Int,
    @Column(name = "changed", nullable = false)
    val changed: Int,
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "changes", columnDefinition = "jsonb", nullable = false)
    val changes: List<Change>,
    @Column(name = "error", columnDefinition = "text")
    val error: String? = null,
    @Column(name = "build_version", length = 64)
    val buildVersion: String? = null,
) : AbstractEntity()
