package com.playchess2earn.chess.livekit

import java.util.Date

/**
 * The two questions about a game's recordings that only the tribunal can
 * answer: who may watch one, and which must outlive the retention window.
 *
 * A recording carries the players' cameras and, with Full capture, their
 * screens, so neither answer can be "any moderator" or "30 days, always": both
 * depend on case state — which panel sits on which case, whether that case is
 * still open, whether it can still be appealed.
 *
 * Declared here rather than in the module that answers it, as
 * `crypto.PayoutHoldPort` is, so the recording code never imports due-process
 * types and the rules about panels and appeal windows stay in the one module
 * that owns them. The edge this makes points `tribunal → livekit`.
 *
 * **One implementation only** — `tribunal.RecordingReviewAdapter`. The
 * recording endpoints and the retention sweep each inject a single
 * [RecordingReviewPort]; a second `@Component` implementing it fails context
 * startup with `NoUniqueBeanDefinitionException`, so a new reason to open or
 * keep a recording is a branch inside that adapter, not a new bean.
 */
interface RecordingReviewPort {
    /**
     * Whether [nickname] sits on the panel of an OPEN case — an appeal
     * included — about [gameId] that names [roundNumber] or no round at all.
     *
     * A resolved case opens nothing, not even to the panel that decided it.
     */
    fun sitsOnOpenPanel(
        nickname: String,
        gameId: String,
        roundNumber: Int,
    ): Boolean

    /**
     * Which of [gameIds] a case still needs the recordings of at [now]: one
     * that is open, escalated to staff, or resolved and still appealable.
     */
    fun heldGameIds(
        gameIds: Collection<String>,
        now: Date,
    ): Set<String>
}
