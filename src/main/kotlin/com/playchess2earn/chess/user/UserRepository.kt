package com.playchess2earn.chess.user

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.JpaSpecificationExecutor
import org.springframework.data.jpa.repository.Query


interface UserRepository : JpaRepository<User, Long>, JpaSpecificationExecutor<User> {
    fun findByEmail(email: String): User?
    fun findByNickname(nickname: String): User?

    /** Active players — the leaderboard "players total". */
    fun countByEnabledTrue(): Long

    /** Nicknames of enabled users, highest-rated first — paginated for the SEO sitemap. */
    @Query("select u.nickname from User u where u.enabled = true order by u.rating desc")
    fun findEnabledNicknames(pageable: Pageable): List<String>

    /** Nicknames of users holding [role] — the Tribunal reviewer pool for MODERATOR. */
    @Query("select u.nickname from User u join u.roles r where r = :role")
    fun findNicknamesByRole(role: UserRole): List<String>
}