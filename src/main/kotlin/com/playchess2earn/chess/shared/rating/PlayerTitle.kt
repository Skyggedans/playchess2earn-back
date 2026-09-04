package com.playchess2earn.chess.shared.rating


/**
 * A player's tier badge.
 *
 * In `shared` rather than `player` because `user` needs it too and
 * `player -> user` already exists — the same reason [ReputationBand] lives
 * beside it.
 *
 * The system holds no FIDE titles, so the tier is derived from the headline
 * rating — the same value the leaderboard already ranks on.
 * Bands are inclusive of [minRating] up to (but not including) the next tier.
 */
enum class PlayerTitle(val minRating: Int) {
    GM(2500),
    IM(2300),
    FM(2100),
    CM(1900);

    // A getter, not an initializer: reading `entries` during the enum's static
    // init (while constants are still being constructed) dereferences the
    // not-yet-populated $VALUES array → ExceptionInInitializerError. Evaluated
    // lazily, `entries` is fully built by the time it's called.
    val maxRating: Int
        get() = if (ordinal == 0) Int.MAX_VALUE else entries[ordinal - 1].minRating - 1

    companion object {
        fun of(rating: Int): PlayerTitle? = entries.firstOrNull { rating >= it.minRating }

        fun parse(label: String): PlayerTitle? =
            entries.firstOrNull { it.name.equals(label, ignoreCase = true) }

        /** The tier above [title], or null when there is none above it. */
        fun above(title: PlayerTitle?): PlayerTitle? =
            when (title) {
                null -> CM
                else -> entries.getOrNull(title.ordinal - 1)
            }
    }
}

/**
 * The badge to show beside a rating.
 *
 * The account's verified playing title when it has one -- V111 reads it off the
 * linked lichess/chess.com account -- and otherwise the tier [rating] earns.
 *
 * One function, because a lobby row and a profile header showing different
 * badges for the same player is the failure this prevents. Previously
 * `UserService` derived the tier straight over the stored value, silently
 * discarding the very thing V111 was added to carry.
 */
fun playerTitleLabel(
    stored: String?,
    rating: Int,
): String? = stored?.takeIf { it.isNotBlank() } ?: PlayerTitle.of(rating)?.name
