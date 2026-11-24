package com.playchess2earn.chess.user

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * The audit trail of hand-made role changes, and the writes on `user_roles`
 * they make (EG-827).
 *
 * The role writes are native and touch `user_roles` alone. Saving a rebuilt
 * `User` would merge every column of an instance loaded earlier back over
 * the row — the EG-508 way of undoing someone else's write — when the only
 * thing changing is one row of the collection table.
 */
interface UserRoleChangeRepository : JpaRepository<UserRoleChange, Long> {
    /**
     * Serialises every hand-made role change in the application. Changes are
     * rare and the rules span accounts — two admins revoking each other at
     * once must not both see the other still an admin — so one global key is
     * the simplest lock that holds. `pg_advisory_xact_lock` returns `void`,
     * hence the `count(*)` around it, which means nothing.
     */
    @IgnorableReturnValue
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(
        nativeQuery = true,
        value = "select count(*) from (select pg_advisory_xact_lock(hashtext('user-roles'))) as claimed",
    )
    fun lockRoleChanges(): Long

    /** The roles [userId] holds right now, read past the persistence context. */
    @Query(nativeQuery = true, value = "select roles from user_roles where user_id = :userId")
    fun rolesOf(@Param("userId") userId: Long): List<String>

    /** Open accounts holding ADMIN — the count the last admin is protected by. */
    @Query(
        nativeQuery = true,
        value =
            "select count(distinct ur.user_id) from user_roles ur join users u on u.id = ur.user_id " +
                "where ur.roles = 'ADMIN' and u.enabled = true",
    )
    fun countOpenAdmins(): Long

    @IgnorableReturnValue
    @Modifying
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(
        nativeQuery = true,
        value =
            "insert into user_roles (user_id, roles) select :userId, :role " +
                "where not exists (select 1 from user_roles where user_id = :userId and roles = :role)",
    )
    fun addRole(
        @Param("userId") userId: Long,
        @Param("role") role: String,
    ): Int

    @IgnorableReturnValue
    @Modifying
    @Transactional(propagation = Propagation.MANDATORY)
    @Query(nativeQuery = true, value = "delete from user_roles where user_id = :userId and roles = :role")
    fun removeRole(
        @Param("userId") userId: Long,
        @Param("role") role: String,
    ): Int

    /** The newest changes first; the id only breaks a tie within one moment. */
    @Query("select c from UserRoleChange c order by c.createdAt desc, c.id desc")
    fun findNewest(pageable: Pageable): List<UserRoleChange>
}
