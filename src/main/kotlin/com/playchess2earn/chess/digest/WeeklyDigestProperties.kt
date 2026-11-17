package com.playchess2earn.chess.digest

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * The weekly digest e-mail (EG-765).
 *
 * When it runs is `digest.weekly.cron` in `digest.weekly.zone`, read by the
 * schedule's own annotation rather than here; [enabled] is the switch an
 * operator reaches for to stop it without a redeploy of the cron.
 */
@ConfigurationProperties(prefix = "digest.weekly")
data class WeeklyDigestProperties(
    val enabled: Boolean = true,
    /** At most this many upcoming events are listed in one digest. */
    val maxTournaments: Int = 5,
)
