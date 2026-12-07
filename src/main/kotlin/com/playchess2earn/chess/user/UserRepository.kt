package com.playchess2earn.chess.user

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional

interface UserRepository :
    JpaRepository<User, Long>,
    JpaSpecificationExecutor<User>,
    UserRowRefresh {
    /**
     * Locks the rows of [ids] until the transaction ends, lowest id first.
     *
     * Every write of a player's ratings takes this before it reads them — a
     * game's settlement, an onboarding seed, a fair-play credit — so the second
     * of two waits here and then reads what the first wrote. Read without it,
     * two of one player's games ending at once both started from the same
     * `user_ratings` row and the second write erased the first (EG-508). The
     * users row and not the ratings row, because a player's first game in a
     * category has no ratings row yet to lock, and the headline is worked out
     * across all of them.
     *
     * Lowest id first because ORDER BY runs before the lock: two settlements
     * seating the same two players in opposite colours queue instead of
     * deadlocking. FOR NO KEY UPDATE and not FOR UPDATE: Postgres checks every
     * insert that refers to this row — a chat line, a ledger entry — with FOR
     * KEY SHARE, which FOR UPDATE would make wait for the settlement.
     */
    @IgnorableReturnValue
    @Query(value = "select id from users where id in (:ids) order by id for no key update", nativeQuery = true)
    fun lockInIdOrder(ids: Collection<Long>): List<Long>

    /**
     * Sets the headline rating and nothing else, unless the row already holds
     * [rating].
     *
     * A merge of a User writes every column from the instance it is given, and
     * the instances a settlement is given were loaded before it: a lobby seat at
     * the start of the request, a principal at sign-in. Each such write undid
     * whatever had been committed to the row since — a reputation change, a
     * linked account (EG-508). Leaves the persistence context alone, so an
     * instance it holds keeps the old figure until it is [refreshed].
     */
    /** Sets or clears the Kickstarter backer badge (EG-877). */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("update User u set u.backerBadgeLabel = :label, u.backerBadgeIcon = :icon where u.id = :id")
    fun updateBackerBadge(
        id: Long,
        label: String?,
        icon: String?,
    ): Int

    @IgnorableReturnValue
    @Modifying(flushAutomatically = true)
    @Query("update User u set u.rating = :rating, u.updatedAt = current_timestamp where u.id = :id and u.rating <> :rating")
    fun updateRating(
        id: Long,
        rating: Int,
    ): Int

    /**
     * The account on [email], whatever case either side is in.
     *
     * Every mail server treats `Alex@x.com` and `alex@x.com` as one mailbox,
     * and so does the unique index on `lower(email)` (V124) that serves this
     * lookup. The exact match it replaces let a Google sign-in on a mixed-case
     * password account open a second account for the same person, and a
     * password reset typed in another case do nothing at all (EG-427). Rows
     * stored before sign-up lower-cased the address are found all the same.
     */
    @Query("select u from User u where lower(u.email) = lower(:email)")
    fun findByEmailIgnoringCase(email: String): User?

    fun findByNickname(nickname: String): User?

    /**
     * Accounts whose nickname starts with [prefix], whatever the case, in
     * nickname order — so an exact match comes first. The admin roles page's
     * lookup (EG-827); [prefix] arrives with `\`, `%` and `_` escaped.
     */
    @Query("select u from User u where lower(u.nickname) like concat(lower(:prefix), '%') escape '\\' order by lower(u.nickname)")
    fun findByNicknamePrefix(
        prefix: String,
        pageable: Pageable,
    ): List<User>

    /** Accounts wearing a Kickstarter backer badge (EG-877), by nickname. */
    fun findByBackerBadgeLabelIsNotNullOrderByNicknameAsc(pageable: Pageable): List<User>

    /**
     * Case-insensitive, because the unique indexes are not: `Alex@x.com` and
     * `alex@x.com` are the same mailbox to every mail server but two distinct
     * rows to Postgres. Checking case-sensitively here would let the second one
     * through the friendly 409 and into a duplicate account.
     */
    fun existsByEmailIgnoreCase(email: String): Boolean

    fun existsByNicknameIgnoreCase(nickname: String): Boolean

    /**
     * Active players — the leaderboard "players total". Enabled, and not an
     * account the platform runs for itself ([UserRole.SERVICE]) nor one of its
     * bots ([UserRole.BOT]).
     */
    @Query(
        """
        select count(u) from User u
        where u.enabled = true
          and not exists (select 1 from User s join s.roles r where s = u and r in (com.playchess2earn.chess.user.UserRole.SERVICE, com.playchess2earn.chess.user.UserRole.BOT))
        """,
    )
    fun countVisible(): Long

    /** Nicknames of visible users, highest-rated first — paginated for the SEO sitemap. */
    @Query(
        """
        select u.nickname from User u
        where u.enabled = true
          and not exists (select 1 from User s join s.roles r where s = u and r in (com.playchess2earn.chess.user.UserRole.SERVICE, com.playchess2earn.chess.user.UserRole.BOT))
        order by u.rating desc
        """,
    )
    fun findVisibleNicknames(pageable: Pageable): List<String>

    /** Nicknames of users holding [role] — the Tribunal reviewer pool for MODERATOR. */
    @Query("select u.nickname from User u join u.roles r where r = :role")
    fun findNicknamesByRole(role: UserRole): List<String>
}
