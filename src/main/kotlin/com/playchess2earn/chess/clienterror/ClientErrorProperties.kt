package com.playchess2earn.chess.clienterror

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * How much the client-error intake accepts, and how long it keeps it.
 *
 * The endpoint is anonymous by design — a crash on the sign-in page is the
 * one nobody would otherwise hear about — so every ceiling here is what stands
 * between "diagnostics" and "unbounded anonymous disk writer".
 */
@ConfigurationProperties(prefix = "client-errors")
data class ClientErrorProperties(
    /**
     * The kill switch. Off, the endpoint still answers 204 so the client never
     * retries, but nothing is logged, counted or stored.
     */
    val enabled: Boolean = true,
    /** How long a row is kept before the sweep removes it. */
    val retention: Duration = Duration.ofDays(30),
    /** How often the retention sweep runs. */
    val sweepRate: Duration = Duration.ofHours(6),
    /**
     * Reports one principal — or, anonymously, one IP — may land per minute.
     * Excess is dropped with the same 204, so a looping client cannot tell
     * and does not retry.
     */
    val maxPerMinute: Int = 60,
    /**
     * Reports the whole platform may land per minute, whoever sends them.
     *
     * The per-caller budget is keyed on a spoofable header for anonymous
     * callers, so on its own it bounds nothing against somebody rotating
     * addresses; this is the ceiling that holds regardless.
     */
    val globalMaxPerMinute: Int = 600,
    /**
     * Bytes a request body may carry before it is refused unread. Nothing
     * else caps a JSON `@RequestBody`: Tomcat's `maxPostSize` is form-only, the
     * multipart limit is multipart-only, and Jackson allows 20M-character
     * strings.
     *
     * Sized to the batch, not to the heap: the validator admits twenty
     * reports of ~6 KB each, and a cap below that turns every full batch —
     * exactly what the client sends after an outage — into a 413 it retries
     * once and then drops, with nobody told. 192 KiB clears that with room
     * for escapes and multibyte text, and is still nothing to a replica.
     */
    val maxBodyBytes: Int = 196_608,
)
