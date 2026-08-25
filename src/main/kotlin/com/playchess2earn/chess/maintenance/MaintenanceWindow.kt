package com.playchess2earn.chess.maintenance

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant


/**
 * One period during which the platform was deliberately unavailable.
 *
 * A row rather than a flag because two different questions are asked of it. The
 * live one — "are we down right now?" — a boolean would answer. The other is
 * asked hours later by the stale-game sweep: "was the platform down while this
 * game sat still?", and only a record with a start and an end can answer that.
 * Without it, a 25-hour outage would void every live game and dock the
 * reputation of whichever side happened to be on move.
 *
 * [endsAt] is a promise to visitors (the "back at 06:30" line) and may be wrong;
 * [endedAt] is what actually happened and is the field every query trusts.
 */
@Entity
@Table(name = "maintenance_windows")
class MaintenanceWindow(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "started_at", nullable = false)
    val startedAt: Instant,
    /** The estimate shown on the wall. Null promises nothing. */
    @Column(name = "ends_at")
    val endsAt: Instant? = null,
    /** Null means still in force — this is the only "are we down" test. */
    @Column(name = "ended_at")
    val endedAt: Instant? = null,
    @Column(name = "note", length = 500)
    val note: String? = null,
    /** Who raised it, for the audit trail. */
    @Column(name = "opened_by")
    val openedBy: String? = null,
) : AbstractEntity()
