package com.playchess2earn.chess.player

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.rating.UserRating
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import jakarta.persistence.criteria.Predicate
import org.springframework.data.jpa.domain.Specification
import java.math.BigDecimal


object PlayerSpecifications {

    /**
     * Builds the leaderboard filter predicate. Aggregate dimensions (time control,
     * stake) are expressed as EXISTS subqueries so the whole thing stays a single
     * paginatable query. [playingUserIds] are the ids currently in a game — passed
     * in because presence isn't a stored column.
     */
    fun matching(
        filter: PlayerFilter,
        playingUserIds: Collection<Long>,
        onlineUserIds: Collection<Long>,
    ): Specification<User> =
        Specification { root, query, cb ->
            val predicates = mutableListOf<Predicate>()

            predicates += cb.isTrue(root.get<Boolean>("enabled"))

            filter.ratingMin?.let {
                predicates += cb.greaterThanOrEqualTo(root.get<Int>("rating"), it)
            }
            filter.ratingMax?.let {
                predicates += cb.lessThanOrEqualTo(root.get<Int>("rating"), it)
            }

            // Country is filtered by exact ISO code (case-insensitive) — the UI
            // sends the code from the dropdown, and users store the code.
            filter.country?.takeIf { it.isNotBlank() }?.let {
                predicates += cb.equal(cb.lower(root.get("country")), it.lowercase())
            }

            filter.search?.takeIf { it.isNotBlank() }?.let {
                predicates += cb.like(cb.lower(root.get("nickname")), "%${it.lowercase()}%")
            }

            if (filter.playing) {
                predicates += if (playingUserIds.isEmpty()) {
                    cb.disjunction()
                } else {
                    root.get<Long>("id").`in`(playingUserIds)
                }
            }

            if (filter.online) {
                predicates += if (onlineUserIds.isEmpty()) {
                    cb.disjunction()
                } else {
                    root.get<Long>("id").`in`(onlineUserIds)
                }
            }

            if (filter.titles.isNotEmpty()) {
                val bands = filter.titles.map { title ->
                    cb.and(
                        cb.greaterThanOrEqualTo(root.get<Int>("rating"), title.minRating),
                        cb.lessThanOrEqualTo(root.get<Int>("rating"), title.maxRating),
                    )
                }

                predicates += cb.or(*bands.toTypedArray())
            }

            if (filter.speeds.isNotEmpty()) {
                val sub = query!!.subquery(Long::class.java)
                val ur = sub.from(UserRating::class.java)

                sub.select(cb.literal(1L)).where(
                    cb.equal(ur.get<User>("user"), root),
                    ur.get<Speed>("speed").`in`(filter.speeds),
                    cb.greaterThan(ur.get<Int>("gamesCount"), 0),
                )

                predicates += cb.exists(sub)
            }

            if (filter.stakes.isNotEmpty()) {
                val sub = query!!.subquery(Long::class.java)
                val lg = sub.from(LobbyGame::class.java)

                val betBands = filter.stakes.map { bucket ->
                    val parts = mutableListOf<Predicate>()

                    bucket.minExclusive?.let {
                        parts += cb.greaterThan(lg.get<BigDecimal>("bet"), it)
                    }
                    bucket.maxInclusive?.let {
                        parts += cb.lessThanOrEqualTo(lg.get<BigDecimal>("bet"), it)
                    }

                    cb.and(*parts.toTypedArray())
                }

                sub.select(cb.literal(1L)).where(
                    cb.or(
                        cb.equal(lg.get<User>("whitePlayer"), root),
                        cb.equal(lg.get<User>("blackPlayer"), root),
                    ),
                    cb.or(*betBands.toTypedArray()),
                )

                predicates += cb.exists(sub)
            }

            cb.and(*predicates.toTypedArray())
        }

    /**
     * Orders the leaderboard by each player's rating in the selected category
     * (the rating-type bar): highest first, with players who have no played
     * rating in that category sorted last, then by headline rating as a stable
     * tiebreak. Exactly one of [variant] / [speed] is set. Applied only to the
     * content query — count queries carry no ORDER BY. Pair with an unsorted
     * `Pageable` so Spring Data doesn't overwrite this ordering.
     */
    fun orderByCategoryRating(variant: GameVariant?, speed: Speed?): Specification<User> =
        Specification { root, query, cb ->
            if (query!!.resultType != java.lang.Long::class.java) {
                val sub = query.subquery(Double::class.java)
                val ur = sub.from(UserRating::class.java)

                val predicates = mutableListOf<Predicate>(
                    cb.equal(ur.get<User>("user"), root),
                    cb.greaterThan(ur.get<Int>("gamesCount"), 0),
                )

                variant?.let { predicates += cb.equal(ur.get<Any>("variant"), it) }
                speed?.let { predicates += cb.equal(ur.get<Any>("speed"), it) }

                sub.select(cb.max(ur.get<Double>("rating"))).where(*predicates.toTypedArray())

                // Unrated-in-category → -1 so they sort below everyone with a rating.
                val categoryRating = cb.coalesce(sub, cb.literal(-1.0))

                query.orderBy(cb.desc(categoryRating), cb.desc(root.get<Int>("rating")))
            }

            cb.conjunction()
        }
}
