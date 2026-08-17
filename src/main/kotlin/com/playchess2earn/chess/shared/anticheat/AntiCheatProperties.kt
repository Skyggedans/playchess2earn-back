package com.playchess2earn.chess.shared.anticheat

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * One switch that stops the whole anti-cheat system doing anything.
 *
 * The system is eight subsystems spread over five modules, each with its own
 * flag: `analysis.auto.enabled`, `fairplay.enabled`, `collusion.enabled`,
 * `tribunal.autodetect.enabled`, `lobby.limits.enabled`, `game.limits.enabled`,
 * `lobby.recording.enforce-for-stakes`, and the matchmaking repeat-pairing
 * cooldown. Those stay, because running half the system while calibrating the
 * other half is the normal state of it. What was missing was a way to stop all
 * of it at once — which is what is actually wanted at three in the morning, when
 * something is refusing honest players or withholding honest payouts and nobody
 * yet knows which part.
 *
 * Lives in `shared` because no feature module owns it: `fairplay`, `collusion`,
 * `tribunal`, `lobby` and `game` all read it, and any of those hosting it would
 * make the other four depend on that one for a boolean.
 *
 * ## What `false` turns off
 *
 * Detection stops: no automatic post-game analysis, no fair-play reports, no
 * collusion scan, no link graph, no tribunal case opening. Prevention stops: no
 * per-pair challenge cap, no rematch ceiling, no mandatory recording, no
 * repeat-pairing cooldown. Enforcement stops: **no payout is held.**
 *
 * That last one is deliberate and is the reason this is a kill switch rather
 * than a detection switch. A kill switch that leaves the most user-visible
 * effect running is not one, and the effect people notice is money not moving.
 * The cost is real, so it is stated plainly: flipping this off releases every
 * automatic hold, including on accounts with an open engine-assistance case.
 * An admin who needs one specific payout stopped while an investigation runs
 * still has the manual withdrawal controls; this flag is for stopping the
 * machine, not for judging a person.
 *
 * Nothing already written is deleted or hidden. Findings, reports and cases stay
 * on disk and stay readable through the admin and moderator endpoints — an
 * investigator reading history while the detector is off is exactly right, and
 * turning the switch back on resumes from where it stopped rather than
 * re-deriving everything.
 *
 * ## It takes a restart
 *
 * This is bound once at startup and nothing here is `@RefreshScope` — the
 * project has no `spring-cloud-context` on the classpath, and pulling it in to
 * make one boolean hot-swappable would change bean proxying across the whole
 * application. So flipping `ANTICHEAT_ENABLED` means a rolling restart, which
 * drops in-flight STOMP connections.
 *
 * Worth knowing before the incident rather than during it: if the thing going
 * wrong is one subsystem, its own flag needs the same restart, so there is no
 * faster lever hiding behind this one. What this buys is not speed, it is not
 * having to know which of eight names to reach for.
 *
 * ## What `false` does not touch
 *
 * On-demand analysis (a player opening the analysis screen) is a product
 * feature, not a detector, and keeps working — it is gated by `analysis.enabled`
 * as it always was. Verdicts a human panel has already returned keep their
 * consequences: this stops the machine accusing people, it does not overturn
 * decisions people made.
 */
@ConfigurationProperties(prefix = "anticheat")
data class AntiCheatProperties(
    /**
     * Whether the anti-cheat system may act at all.
     *
     * Default on. Every subsystem checks this in addition to its own flag, so
     * this can only ever remove behaviour — switching it on does not enable
     * anything an operator had deliberately turned off underneath it.
     */
    val enabled: Boolean = true,
)
