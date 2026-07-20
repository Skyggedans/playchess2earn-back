package com.playchess2earn.chess.tribunal

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration


/** Case voting parameters. */
@ConfigurationProperties(prefix = "tribunal")
data class TribunalProperties(
    val votingWindow: Duration = Duration.ofHours(48),
    val panelSize: Int = 5,
    val verdictThreshold: Int = 4,
    val opponentExclusionWindow: Duration = Duration.ofDays(90),
    val minRationaleChars: Int = 20,
    /** Days a [TribunalLockPolicy.TEMPORARY] account lock stands for. */
    val temporaryLockDays: Long = 30,
)

/** Requirements to become a moderator (checked live; the role is the membership). */
@ConfigurationProperties(prefix = "tribunal.moderator")
data class TribunalModeratorProperties(
    val minReputation: Int = 90,
    val minGames: Int = 500,
    val minAccountAgeMonths: Int = 6,
)

/** Auto-detector thresholds for opening engine-assistance cases. */
@ConfigurationProperties(prefix = "tribunal.autodetect")
data class TribunalAutoDetectProperties(
    val enabled: Boolean = true,
    val accuracyThreshold: Double = 92.0,
    val windowGames: Int = 4,
    val checkRate: Duration = Duration.ofHours(6),
)
