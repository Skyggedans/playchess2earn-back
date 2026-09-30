package com.playchess2earn.chess.user

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Query


interface UserRepository : JpaRepository<User, Long>, JpaSpecificationExecutor<User> {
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
     * Case-insensitive, because the unique indexes are not: `Alex@x.com` and
     * `alex@x.com` are the same mailbox to every mail server but two distinct
     * rows to Postgres. Checking case-sensitively here would let the second one
     * through the friendly 409 and into a duplicate account.
     */
    fun existsByEmailIgnoreCase(email: String): Boolean

    fun existsByNicknameIgnoreCase(nickname: String): Boolean

    /**
     * Active players — the leaderboard "players total". Enabled, and not an
     * account the platform runs for itself ([UserRole.SERVICE]).
     */
    @Query(
        """
        select count(u) from User u
        where u.enabled = true
          and not exists (select 1 from User s join s.roles r where s = u and r = com.playchess2earn.chess.user.UserRole.SERVICE)
        """,
    )
    fun countVisible(): Long

    /** Nicknames of visible users, highest-rated first — paginated for the SEO sitemap. */
    @Query(
        """
        select u.nickname from User u
        where u.enabled = true
          and not exists (select 1 from User s join s.roles r where s = u and r = com.playchess2earn.chess.user.UserRole.SERVICE)
        order by u.rating desc
        """,
    )
    fun findVisibleNicknames(pageable: Pageable): List<String>

    /** Nicknames of users holding [role] — the Tribunal reviewer pool for MODERATOR. */
    @Query("select u.nickname from User u join u.roles r where r = :role")
    fun findNicknamesByRole(role: UserRole): List<String>
}