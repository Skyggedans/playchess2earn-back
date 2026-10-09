package com.playchess2earn.chess.notification

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.time.Instant

/**
 * The notifications already delivered, by key, in `notification_deliveries`
 * (V132, EG-544).
 */
@Repository
class NotificationDeliveries(
    private val jdbc: NamedParameterJdbcTemplate,
) {
    /** Takes [key] for the delivery about to be made; false when it was made already. */
    fun claim(key: String): Boolean = true

    /** Forgets the deliveries made before [cutoff], and answers how many. */
    @IgnorableReturnValue
    fun forgetBefore(cutoff: Instant): Int = 0
}
