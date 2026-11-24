package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.io.Serializable
import java.math.BigDecimal

/**
 * One player's AI analysis credits (EG-807): what they have left to spend.
 *
 * Opened with the welcome credit the first time anything spends or buys
 * credits for the player, by a conflict-safe insert — so every account, old
 * or new, gets the welcome credit exactly once, and a player with no row
 * reads as holding it. Written only through [AnalysisCreditAccountRepository]'s
 * statements, under the row's lock. No FK on the user, as on the other
 * counters.
 */
@Entity
@Table(name = "analysis_credit_accounts")
class AnalysisCreditAccount(
    @Id
    @Column(name = "user_id")
    val userId: Long,
    @Column(nullable = false)
    val balance: Int = 0,
) : AbstractEntity()

/** Why a player's credits moved. */
enum class AnalysisCreditEntryKind {
    /** The account's one free credit, on opening. */
    WELCOME,

    /** A pack bought from the wallet balance; the money side is `AI_ANALYSIS_PURCHASE`. */
    PURCHASE,

    /** A round unlocked: its recap and the first questions. */
    UNLOCK,

    /** More questions on a round already unlocked, once its own ran out. */
    TOP_UP,

    /**
     * Credits a promotion paid in place of cash, once its tier's cap or the
     * campaign's budget was spent (EG-815), under the prize's idempotency key.
     */
    PROMO,
}

/**
 * One movement of a player's credits (EG-807): the credits' own append-only
 * ledger, beside the money ledger a purchase also writes to.
 *
 * [credits] is the signed change and [balanceAfter] the balance once it was
 * applied. A purchase carries its pack, its price and the client's
 * [idempotencyKey], unique per player, so a purchase sent twice is bought
 * once; a spend carries the round it was spent on.
 */
@Entity
@Table(
    name = "analysis_credit_entries",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_analysis_credit_entries_key", columnNames = ["user_id", "idempotency_key"]),
    ],
    indexes = [
        Index(name = "idx_analysis_credit_entries_user", columnList = "user_id, created_at"),
    ],
)
class AnalysisCreditEntry(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val kind: AnalysisCreditEntryKind,
    @Column(nullable = false)
    val credits: Int,
    @Column(name = "balance_after", nullable = false)
    val balanceAfter: Int,
    @Column(name = "pack_id", length = 32)
    val packId: String? = null,
    @Column(name = "price_usd")
    val priceUsd: BigDecimal? = null,
    @Column(name = "game_id")
    val gameId: String? = null,
    @Column(name = "round_number")
    val roundNumber: Int? = null,
    @Column(name = "idempotency_key", length = 64)
    val idempotencyKey: String? = null,
) : AbstractEntity()

/** Composite key: one unlock per player and round. */
data class AnalysisUnlockId(
    val userId: Long = 0,
    val gameId: String = "",
    val roundNumber: Int = 0,
) : Serializable

/**
 * One player's unlock of one round's AI analysis (EG-807): the recap, and the
 * coach questions they have been sold and asked about it.
 *
 * Written only through [AnalysisUnlockRepository]'s statements. A question
 * is counted by a conditional update that refuses one past
 * [questionsGranted], and given back when its answer never came.
 */
@Entity
@Table(name = "analysis_unlocks")
@IdClass(AnalysisUnlockId::class)
class AnalysisUnlock(
    @Id
    @Column(name = "user_id")
    val userId: Long,
    @Id
    @Column(name = "game_id")
    val gameId: String,
    @Id
    @Column(name = "round_number")
    val roundNumber: Int,
    @Column(name = "questions_granted", nullable = false)
    val questionsGranted: Int,
    @Column(name = "questions_used", nullable = false)
    val questionsUsed: Int = 0,
    @Column(name = "credits_spent", nullable = false)
    val creditsSpent: Int = 1,
) : AbstractEntity()

interface AnalysisCreditAccountRepository : JpaRepository<AnalysisCreditAccount, Long> {
    /** Opens the account with [welcome] credits; 1 when it was opened, 0 when it was already there. */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into analysis_credit_accounts (user_id, balance, created_at, updated_at)
            values (:userId, :welcome, now(), now())
            on conflict (user_id) do nothing
        """,
    )
    fun open(
        @Param("userId") userId: Long,
        @Param("welcome") welcome: Int,
    ): Int

    /**
     * The balance, read under the row's lock: every write to a player's
     * credits takes it first, so two purchases, or a purchase and an unlock,
     * run one after the other. A scalar, never the entity, so nothing stale
     * from the persistence context answers it.
     */
    @Query(nativeQuery = true, value = "select balance from analysis_credit_accounts where user_id = :userId for update")
    fun lockBalance(
        @Param("userId") userId: Long,
    ): Int?

    /** The balance without a lock, for display; null before the account is opened. */
    @Query(nativeQuery = true, value = "select balance from analysis_credit_accounts where user_id = :userId")
    fun balanceOf(
        @Param("userId") userId: Long,
    ): Int?

    /** Moves the balance by [delta]; 0 when it would go below zero. */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            update analysis_credit_accounts set balance = balance + :delta, updated_at = now()
            where user_id = :userId and balance + :delta >= 0
        """,
    )
    fun add(
        @Param("userId") userId: Long,
        @Param("delta") delta: Int,
    ): Int
}

interface AnalysisCreditEntryRepository : JpaRepository<AnalysisCreditEntry, Long> {
    /** The purchase the player already made under [idempotencyKey], if any. */
    fun findByUserIdAndIdempotencyKey(
        userId: Long,
        idempotencyKey: String,
    ): AnalysisCreditEntry?
}

interface AnalysisUnlockRepository : JpaRepository<AnalysisUnlock, AnalysisUnlockId> {
    /** Questions the player has left on the round; null when they have not unlocked it. */
    @Query(
        nativeQuery = true,
        value = """
            select questions_granted - questions_used from analysis_unlocks
            where user_id = :userId and game_id = :gameId and round_number = :roundNumber
        """,
    )
    fun questionsLeft(
        @Param("userId") userId: Long,
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
    ): Int?

    /** Unlocks the round with [questions] questions; 0 when it was already unlocked. */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            insert into analysis_unlocks
                (user_id, game_id, round_number, questions_granted, questions_used, credits_spent, created_at, updated_at)
            values (:userId, :gameId, :roundNumber, :questions, 0, 1, now(), now())
            on conflict (user_id, game_id, round_number) do nothing
        """,
    )
    fun unlock(
        @Param("userId") userId: Long,
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
        @Param("questions") questions: Int,
    ): Int

    /** Adds [questions] to a round whose questions are all used; 0 when some are left. */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            update analysis_unlocks
            set questions_granted = questions_granted + :questions, credits_spent = credits_spent + 1, updated_at = now()
            where user_id = :userId and game_id = :gameId and round_number = :roundNumber
              and questions_used >= questions_granted
        """,
    )
    fun topUp(
        @Param("userId") userId: Long,
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
        @Param("questions") questions: Int,
    ): Int

    /**
     * Counts one question if the round has one left: 1 when it was counted,
     * 0 when the round is not unlocked or has none left. One conditional
     * update, so two questions sent at once cannot both take the last one.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            update analysis_unlocks set questions_used = questions_used + 1, updated_at = now()
            where user_id = :userId and game_id = :gameId and round_number = :roundNumber
              and questions_used < questions_granted
        """,
    )
    fun takeQuestion(
        @Param("userId") userId: Long,
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
    ): Int

    /** Gives back a question whose answer never came. */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        nativeQuery = true,
        value = """
            update analysis_unlocks set questions_used = questions_used - 1, updated_at = now()
            where user_id = :userId and game_id = :gameId and round_number = :roundNumber and questions_used > 0
        """,
    )
    fun giveQuestionBack(
        @Param("userId") userId: Long,
        @Param("gameId") gameId: String,
        @Param("roundNumber") roundNumber: Int,
    ): Int
}
