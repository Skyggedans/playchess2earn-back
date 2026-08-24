package com.playchess2earn.chess.chat

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Ceilings on what one account may post, and how fast.
 *
 * These are flood controls, not moderation: they do not decide anybody is
 * abusive, they stop one person from owning a room. That distinction is why
 * this has its own kill switch rather than hanging off `anticheat.enabled` —
 * that flag is scoped to cheat detection and payout holds, and turning the
 * detector off at three in the morning must not simultaneously open every chat
 * room to a flooder.
 *
 * Every limit is counted **per user across all rooms**, not per room: a limit
 * scoped to one room is defeated by opening two.
 */
@ConfigurationProperties(prefix = "chat.limits")
data class ChatLimitsProperties(
    /**
     * The kill switch. When false only the empty-message check survives — a
     * blank message is not a limit, it is malformed input.
     */
    val enabled: Boolean = true,
    /**
     * Characters one message may carry, counted after normalization.
     *
     * Also the reason the column is `text`: it used to be the `varchar(255)`
     * `ddl-auto` inferred, and exceeding it threw a
     * `DataIntegrityViolationException` that never reached the sender.
     */
    val maxLength: Int = 500,
    /**
     * Messages in one page of a direct thread.
     *
     * A ceiling that can be LOWERED but not raised: the query behind it is
     * `findTop50By…`, and `Top50` is a literal no parameter can move — the same
     * constraint `ChatRepository`'s `Top200` records.
     */
    val directPageSize: Int = 50,
    /** Messages allowed inside [window]. */
    val messagesPerWindow: Int = 5,
    val window: Duration = Duration.ofSeconds(10),
    /**
     * Floor on the gap between two messages.
     *
     * [messagesPerWindow] alone permits a burst of five in one breath, which
     * reads as a flood even though the ten-second budget is intact.
     */
    val minInterval: Duration = Duration.ofMillis(700),
    /** How long the same text from the same person is suppressed as a repeat. */
    val duplicateWindow: Duration = Duration.ofSeconds(30),
    /**
     * Messages a room's history returns, newest first.
     *
     * An arena room is platform-wide and runs for hours behind an endpoint that
     * permits anonymous reads; unbounded, it is a free full-table scan. The
     * repository's derived query fixes its own literal ceiling, so this may be
     * lowered but not raised past it.
     */
    val historySize: Int = 200,
    /**
     * Reports one account may file per hour.
     *
     * The report button is otherwise a flood vector aimed at the Tribunal's
     * intake queue rather than at a room.
     */
    val reportsPerHour: Int = 10,
    /**
     * How long chat is kept. Null = forever, which is the state this arrived in.
     *
     * Chat is free-text user content served without authentication and, until
     * this existed, retained indefinitely with no erasure path anywhere in the
     * product. A window bounds that; it does not answer a deletion *request*,
     * which still needs an account-erasure path that does not exist yet.
     *
     * Off by default so enabling it is somebody's decision with a number
     * attached, not a silent data loss on the next deploy.
     */
    val retention: Duration? = null,
    /** How often the retention sweep runs. */
    val retentionSweepRate: Duration = Duration.ofHours(6),
)
