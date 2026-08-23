package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint

/**
 * Someone who wants to be told when a tournament starts, without entering it.
 *
 * Entrants are reminded already -- they are on the roster, and
 * [TournamentLifecycleService.remindStartingSoon] reads it. This is the other
 * half: a watcher on the hub's quiet-hours schedule who is deciding whether to
 * turn up, and would otherwise have to buy a seat to be nudged about one.
 *
 * Unique on the pair, so the button is a toggle rather than a counter.
 */
@Entity
@Table(
    name = "tournament_reminders",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_tournament_reminders", columnNames = ["tournament_id", "user_id"]),
    ],
)
class TournamentReminder(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tournament_id", referencedColumnName = "id", nullable = false)
    val tournament: Tournament,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
) : AbstractEntity()
