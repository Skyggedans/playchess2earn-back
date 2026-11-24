package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * One stake counted toward a player's bonus wagering (EG-815), kept so that a
 * redelivered settlement counts nothing twice.
 *
 * [reference] is the settled round — `LobbyGame:<game id>#<round>` — and is
 * unique per player, so the insert that records it is also the idempotency
 * check.
 */
@Entity
@Table(
    name = "bonus_wagers",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_bonus_wagers_user_reference", columnNames = ["user_id", "reference"]),
    ],
)
class BonusWager(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false, length = 128)
    val reference: String,
    @Column(nullable = false, precision = 38, scale = 2)
    val amount: BigDecimal,
) : AbstractEntity()

interface BonusWagerRepository : JpaRepository<BonusWager, Long> {
    /** Records the stake once; 0 when this round was already counted for this player. */
    @Modifying
    @Transactional
    @Query(
        value = """
        insert into bonus_wagers (user_id, reference, amount, created_at, updated_at)
        values (:userId, :reference, :amount, now(), now())
        on conflict (user_id, reference) do nothing
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("userId") userId: Long,
        @Param("reference") reference: String,
        @Param("amount") amount: BigDecimal,
    ): Int
}
