package com.playchess2earn.chess.tournament

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** The house schedule's switches (EG-737) — see [PlatformArenaPlan] for the schedule itself. */
@ConfigurationProperties(prefix = "tournament.platform")
data class PlatformArenaProperties(
    /** Master switch: off, the platform creates no arenas of its own. */
    val enabled: Boolean = true,
    /** How far ahead the schedule is kept filled. */
    val horizon: Duration = Duration.ofHours(36),
    /** How often the job looks. */
    val checkRate: Duration = Duration.ofMinutes(10),
    /** The account the arenas are organised under; made on first use. */
    val organizerEmail: String = "arenas@playchess2earn.com",
    val organizerNickname: String = "PlayChess2Earn",
    /** Seats in a house arena. */
    val maxPlayers: Int = 500,
)
