package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.LocalDate

/**
 * One device that opened this tournament's page on one day.
 *
 * A visitor count, not an impression count — nothing here records a render, so
 * nothing here can be turned into a rate. Deduplicated per device per day by
 * the unique constraint, so a refresh is not a second view.
 *
 * [tournamentId] is a plain scalar with no foreign key, exactly as
 * `SponsorVisit.sponsorId` is: an analytics row must never be the reason a
 * tournament cannot be deleted.
 */
@Entity
@Table(
    name = "tournament_visits",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["tournament_id", "visitor_key", "day"]),
    ],
)
class TournamentVisit(
    /**
     * Identity, not a sequence: the row is written by a native idempotent
     * insert that names no id, so the column's own default has to supply one.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "tournament_id", nullable = false)
    val tournamentId: String,
    /** Salted hash of IP + User-Agent. Collapses one device; identifies nobody. */
    @Column(name = "visitor_key", nullable = false)
    val visitorKey: String,
    @Column(nullable = false)
    val day: LocalDate,
) : AbstractEntity()
