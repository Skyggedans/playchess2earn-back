package com.playchess2earn.chess.player

import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

/**
 * A column the players board can be ordered by, and where its value comes from.
 *
 * The wire name is the DTO field it sorts, so `?sort=earned,desc` names the very
 * number the column shows. Three of the five live on the [PlayerStats] read
 * model and are applied as a correlated subquery in the specification; the other
 * two are columns on `users` and go through the `Pageable` untouched.
 *
 * Unknown keys are rejected rather than defaulted: Spring Data does not validate
 * sort property names, so a typo would otherwise surface as a 500 from the
 * repository today and as a silently wrong order the day someone adds a matching
 * field.
 */
enum class PlayerSortKey(
    val wire: String,
    /** The [PlayerStats] property this orders by, or null for a `users` column. */
    val statProperty: String?,
) {
    EARNED("earned", "totalWon"),
    WIN_PCT("winPct", "winPct"),
    GAMES("games", "games"),
    RATING("rating", null),
    JOINED("joinedAt", null),
    ;

    /** True when the ordering has to be expressed against the read model. */
    val isReadModel: Boolean get() = statProperty != null

    /** The `users` column this maps to. Meaningless for read-model keys. */
    val userProperty: String get() = if (this == JOINED) "createdAt" else "rating"

    companion object {
        val DEFAULT: PlayerSortKey = RATING

        /**
         * Resolves a wire sort property, or null if it is not one we serve.
         *
         * `createdAt` is accepted as a deprecated alias for `joinedAt`: it is
         * what the shipped Flutter client sends, and a deploy ordering accident
         * must not break the "Newest" sort.
         */
        fun parse(property: String): PlayerSortKey? =
            when (property) {
                "createdAt" -> JOINED
                else -> entries.firstOrNull { it.wire == property }
            }
    }
}

/** A resolved board ordering: which column, which way. */
data class PlayerSorting(
    val key: PlayerSortKey = PlayerSortKey.DEFAULT,
    val direction: Sort.Direction = Sort.Direction.DESC,
) {
    companion object {
        /**
         * Reads the request's sort, refusing anything we do not serve.
         *
         * Only the first order is honoured: the board sorts on one column at a
         * time, and quietly applying a second would make the visible caret a lie.
         *
         * @throws ResponseStatusException 400 for an unknown sort property.
         */
        fun from(pageable: Pageable): PlayerSorting {
            val order = pageable.sort.firstOrNull() ?: return PlayerSorting()
            val key = PlayerSortKey.parse(order.property)
                ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported sort: ${order.property}")

            return PlayerSorting(key = key, direction = order.direction ?: Sort.Direction.DESC)
        }
    }
}
