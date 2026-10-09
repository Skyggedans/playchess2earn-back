package com.playchess2earn.chess.notification

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant

/**
 * The notifications already delivered, by key, in `notification_deliveries`
 * (V132, EG-544).
 *
 * A key is taken in the delivering listener's transaction, so it stands or
 * falls with the delivery: a listener that rolls back gives it up, and the
 * retry delivers. Two deliveries of one key at once settle it in Postgres:
 * the second waits on the first's row and, once that commits, finds it taken.
 */
@Repository
class NotificationDeliveries(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    /** Takes [key] for the delivery about to be made; false when it was made already. */
    fun claim(key: String): Boolean =
        jdbc.update(
            "insert into notification_deliveries (dedup_key) values (:key) on conflict (dedup_key) do nothing",
            mapOf("key" to key),
        ) == 1

    /** Forgets the deliveries made before [cutoff], and answers how many. */
    @IgnorableReturnValue
    fun forgetBefore(cutoff: Instant): Int =
        jdbc.update(
            "delete from notification_deliveries where created_at < :cutoff",
            mapOf("cutoff" to Timestamp.from(cutoff)),
        )
}
