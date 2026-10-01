package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.mapping.PropertyPath
import org.springframework.http.HttpStatus

/**
 * The order the public lobby is listed in: the paid boost, then whatever the
 * viewer picked, then newest first, then the id.
 *
 * The boost leads whatever the viewer picks — priority over their own ordering
 * is what its creator paid for. The last two keys are the rank's own tiebreak
 * (`LobbyRepository.findPosition`, EG-371), so with no choice from the viewer,
 * or the client's default `newest`, a row's place in the list is its rank: by
 * construction, not because the client happens to ask for `createdAt,desc`
 * (EG-374). The id is what makes the order total. Without it, two games created
 * in the same millisecond had no order, and a page break between them could
 * show one of them twice and the other never.
 *
 * A key named twice keeps its first mention, so a viewer cannot demote the
 * boost and `newest` does not repeat the creation time.
 */
object LobbyListOrder {
    private val boost = Sort.Order.desc("commission")

    private val tiebreak = listOf(Sort.Order.desc("createdAt"), Sort.Order.asc("id"))

    /** The viewer's [choice], wrapped in the keys that make it a total order. */
    fun of(choice: Sort): Sort {
        choice.forEach(::requireOnGame)

        return Sort.by((listOf(boost) + choice.toList() + tiebreak).distinctBy { it.property })
    }

    /** [pageable] with its sort replaced by the total order built around it. */
    fun of(pageable: Pageable): Pageable =
        if (pageable.isPaged) {
            PageRequest.of(pageable.pageNumber, pageable.pageSize, of(pageable.sort))
        } else {
            Pageable.unpaged(of(pageable.sort))
        }

    /**
     * Refuses a key that is not a path on [LobbyGame] before it reaches the
     * query, as a 400.
     *
     * Hibernate refuses one too, but that reached the caller as a 400 by a
     * detour: the repository proxy wraps Hibernate's `IllegalArgumentException`
     * in an `InvalidDataAccessApiUsageException`, `ControllerAdvice` matched it
     * on the cause, and the body was Hibernate's message, which carries the
     * whole query. Spring Data reads more than Hibernate does — it takes
     * `creator_reputation` for `creator.reputation` — so a key counts only when
     * it already is the path it resolves to.
     */
    private fun requireOnGame(order: Sort.Order) {
        val path =
            try {
                PropertyPath.from(order.property, LobbyGame::class.java).toDotPath()
            } catch (e: RuntimeException) {
                // PropertyReferenceException for a name the game does not carry,
                // IllegalStateException for one with no name in it at all.
                null
            }

        if (path != order.property) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The lobby cannot be sorted by '${order.property}'")
        }
    }
}
