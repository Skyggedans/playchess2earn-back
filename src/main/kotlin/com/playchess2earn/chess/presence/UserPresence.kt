package com.playchess2earn.chess.presence

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * When an account was last known to be connected.
 *
 * A table rather than a column on `users`, for two reasons. It is written on
 * every connect and every disconnect, and putting that churn on the `users` row
 * would rewrite — and evict from the entity cache — the row every read path in
 * the application touches. And `presence` cannot depend on `user`: `friend`,
 * `game` and `player` already depend on `presence`, and the profile is about to
 * read presence from `user`, so an edge the other way would close a cycle.
 *
 * Live presence stays in Redis (see [OnlinePresenceService]). This is only the
 * part that has to outlive a cache: a key there expires in twelve hours, and
 * "last seen three days ago" is a sentence Redis cannot say.
 */
@Entity
@Table(name = "user_presence")
class UserPresence(
    @Id
    @Column(name = "user_id")
    val userId: Long = 0,
    @Column(name = "last_seen_at", nullable = false)
    var lastSeenAt: Instant = Instant.EPOCH,
)

interface UserPresenceRepository : JpaRepository<UserPresence, Long> {
    /**
     * Stamps [at] against [userId], inserting the row if this is the first time.
     *
     * Native upsert rather than read-modify-write: two tabs closing at once are
     * two concurrent stamps for one account, and the loser of a
     * `findById`-then-`save` race would either lose an update or fail on the
     * primary key. `greatest` keeps the newer of the two stamps whichever order
     * they land in.
     *
     * In a transaction of its own (EG-504): the arrival or departure it dates
     * is a Redis call that cannot be taken back, and a refused statement marks
     * the transaction it runs in rollback-only even when the exception is
     * caught. Run in the caller's, it made that caller's commit throw after
     * Redis had already said "last", and the departure was lost.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Modifying
    @Query(
        value = """
        insert into user_presence (user_id, last_seen_at)
        values (:userId, :at)
        on conflict (user_id) do update
        set last_seen_at = greatest(user_presence.last_seen_at, excluded.last_seen_at)
        """,
        nativeQuery = true,
    )
    fun stamp(userId: Long, at: Instant)
}
