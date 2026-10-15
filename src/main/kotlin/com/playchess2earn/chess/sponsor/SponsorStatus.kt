package com.playchess2earn.chess.sponsor

/**
 * Where a brand is in its life on the platform.
 *
 * There is no KYC/KYB identity provider in this stack (player KYC is a person
 * reading photos, and brands get no such check) — [ApiErrorCode][com.playchess2earn.chess.shared.exception.ApiErrorCode]'s
 * own doc says as much. [VERIFIED] therefore means "a human at PlayChess2Earn
 * looked at this brand and said yes", and the badge on the public page is
 * worded that way. Calling it KYB would be borrowing a word for an assurance
 * nobody performed.
 *
 * Adding a value REQUIRES a Flyway migration widening the `sponsors.status`
 * CHECK constraint — `ddl-auto=update` will not touch it.
 */
enum class SponsorStatus(
    /** Whether `/sponsors/{slug}` renders this brand to the world. */
    val isPublic: Boolean,
    /** Whether the brand may fund anything. */
    val canSpend: Boolean,
) {
    /** Registered, not yet submitted. Visible only to its own members. */
    DRAFT(isPublic = false, canSpend = false),

    /** Submitted, waiting on a human. Still private. */
    PENDING_REVIEW(isPublic = false, canSpend = false),

    /** Approved. The only status that both renders publicly and may spend. */
    VERIFIED(isPublic = true, canSpend = true),

    /**
     * Approved once, spending suspended. The page stays up because the events
     * it already funded are real and the brand is named on them; taking the
     * page down would orphan every link on those tournaments.
     */
    RESTRICTED(isPublic = true, canSpend = false),

    REJECTED(isPublic = false, canSpend = false),

    /** Closed by its owner. Past events keep their snapshot; nothing new. */
    CLOSED(isPublic = false, canSpend = false),
}
