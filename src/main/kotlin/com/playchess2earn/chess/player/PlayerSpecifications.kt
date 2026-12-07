package com.playchess2earn.chess.player

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.rating.UserRating
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.rating.PlayerTitle
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.criteria.Predicate
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.domain.Specification
import java.math.BigDecimal


object PlayerSpecifications {

    /**
     * Builds the leaderboard filter predicate. Aggregate dimensions (time control,
     * stake) are expressed as EXISTS subqueries so the whole thing stays a single
     * paginatable query. The three presence sets are passed in because presence
     * isn't a stored column; each is already narrowed to what this viewer may
     * see, so a hidden player cannot leak through the filter.
     */
    fun matching(
        filter: PlayerFilter,
        playingUserIds: Collection<Long>,
        onlineUserIds: Collection<Long>,
        idleUserIds: Collection<Long>,
    ): Specification<User> =
        Specification { root, query, cb ->
            val predicates = mutableListOf<Predicate>()

            predicates += cb.isTrue(root.get<Boolean>("enabled"))
            // The platform's own service accounts (the deploy canary) are not players.
            predicates += cb.isNotMember(UserRole.SERVICE, root.get<Collection<UserRole>>("roles"))
            // Nor are the bots (EG-882): their games show, they are not ranked.
            predicates += cb.isNotMember(UserRole.BOT, root.get<Collection<UserRole>>("roles"))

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
                // On the site and not at a board: idle counts, see PlayerFilter.
                val onSite = onlineUserIds + idleUserIds

                predicates += if (onSite.isEmpty()) {
                    cb.disjunction()
                } else {
                    root.get<Long>("id").`in`(onSite)
                }
            }

            if (filter.idle) {
                predicates += if (idleUserIds.isEmpty()) {
                    cb.disjunction()
                } else {
                    root.get<Long>("id").`in`(idleUserIds)
                }
            }

            if (filter.titles.isNotEmpty()) {
                // Match the badge the row actually renders, which is what
                // `playerTitleLabel` resolves: the verified title when the account
                // has one, the rating tier otherwise. Filtering on the tier alone
                // — as this did — hands a WIM back under the FM chip and never
                // under her own, because her rating sits in the FM band.
                val hasStored = cb.and(
                    cb.isNotNull(root.get<String>("title")),
                    cb.notEqual(root.get<String>("title"), ""),
                )
                val storedMatches = cb.and(hasStored, cb.upper(root.get("title")).`in`(filter.titles))

                val bands = filter.titles.mapNotNull(PlayerTitle::parse).map { tier ->
                    cb.and(
                        cb.greaterThanOrEqualTo(root.get<Int>("rating"), tier.minRating),
                        cb.lessThanOrEqualTo(root.get<Int>("rating"), tier.maxRating),
                    )
                }
                val derivedMatches = if (bands.isEmpty()) {
                    // Only women's titles were asked for; nothing is derivable.
                    cb.disjunction()
                } else {
                    cb.and(cb.not(hasStored), cb.or(*bands.toTypedArray()))
                }

                predicates += cb.or(storedMatches, derivedMatches)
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

                query.orderBy(
                    cb.desc(categoryRating),
                    cb.desc(root.get<Int>("rating")),
                    // A total order, so a row cannot land on two pages or neither.
                    cb.asc(root.get<Long>("id")),
                )
            }

            cb.conjunction()
        }

    /**
     * Orders the board by a [PlayerStats] column: total winnings, win rate or
     * games played.
     *
     * A correlated subquery rather than a join, because there is no association
     * to traverse and there must not be one — `PlayerStats` lives in `player`
     * and `User` in `user`, so an inverse `User.stats` would close a module
     * cycle. Coalescing to zero gives the join's LEFT semantics: a player who
     * has never finished a game has no row, and must sort as zero rather than
     * vanish off the board, which an inner join would do.
     *
     * Applied only to the content query — count queries carry no ORDER BY. Pair
     * with an unsorted `Pageable` so Spring Data doesn't overwrite this.
     */
    fun orderByStat(key: PlayerSortKey, direction: Sort.Direction): Specification<User> =
        Specification { root, query, cb ->
            if (query!!.resultType != java.lang.Long::class.java) {
                // Two arms only because the read model stores money as a decimal
                // and the counts as integers, and a coalesce has to agree with
                // its subquery about which it is.
                val value = if (key == PlayerSortKey.EARNED) {
                    val sub = query.subquery(BigDecimal::class.java)
                    val stats = sub.from(PlayerStats::class.java)

                    sub.select(stats.get(key.statProperty!!))
                        .where(cb.equal(stats.get<Long>("userId"), root.get<Long>("id")))

                    cb.coalesce(sub, cb.literal(BigDecimal.ZERO))
                } else {
                    val sub = query.subquery(Int::class.javaObjectType)
                    val stats = sub.from(PlayerStats::class.java)

                    sub.select(stats.get(key.statProperty!!))
                        .where(cb.equal(stats.get<Long>("userId"), root.get<Long>("id")))

                    cb.coalesce(sub, cb.literal(0))
                }

                query.orderBy(
                    if (direction.isAscending) cb.asc(value) else cb.desc(value),
                    cb.desc(root.get<Int>("rating")),
                    cb.asc(root.get<Long>("id")),
                )
            }

            cb.conjunction()
        }
}
