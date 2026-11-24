package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table

/** Which way a [UserRoleChange] went. */
enum class UserRoleChangeAction {
    GRANT,
    REVOKE,
}

/**
 * One role an admin granted or revoked by hand (EG-827): who did it, to whom,
 * which role and which way. Written only when the change took effect, so a
 * repeated grant or a revoke of a role the account does not hold leaves no
 * row. Never updated; [createdAt] is the moment of the change.
 */
@Entity
@Table(
    name = "user_role_changes",
    indexes = [
        Index(name = "idx_user_role_changes_created", columnList = "created_at"),
    ],
)
class UserRoleChange(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "actor_user_id", nullable = false)
    val actorUserId: Long,
    @Column(name = "target_user_id", nullable = false)
    val targetUserId: Long,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val role: UserRole,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    val action: UserRoleChangeAction,
) : AbstractEntity()
