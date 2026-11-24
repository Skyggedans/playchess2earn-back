package com.playchess2earn.chess.promotion

import jakarta.persistence.EntityManager
import jakarta.persistence.LockModeType
import jakarta.persistence.PersistenceContext
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

interface PromotionCampaignRepository :
    JpaRepository<PromotionCampaign, Long>,
    PromotionRowLock {
    fun findAllByStatusOrderByStartsAtAscIdAsc(status: PromotionStatus): List<PromotionCampaign>

    fun findAllByOrderByCreatedAtDescIdDesc(): List<PromotionCampaign>
}

interface PromotionParticipantRepository : JpaRepository<PromotionParticipant, Long> {
    fun findByCampaignIdAndUserId(
        campaignId: Long,
        userId: Long,
    ): PromotionParticipant?

    fun countByCampaignId(campaignId: Long): Long

    /** Opens the player's row once; 0 when it was already there. */
    @Modifying
    @Transactional
    @Query(
        value = """
        insert into promotion_participants (campaign_id, user_id, attempts_used, created_at, updated_at)
        values (:campaignId, :userId, 0, now(), now())
        on conflict (campaign_id, user_id) do nothing
        """,
        nativeQuery = true,
    )
    fun insertIfAbsent(
        @Param("campaignId") campaignId: Long,
        @Param("userId") userId: Long,
    ): Int
}

interface PromotionAttemptRepository : JpaRepository<PromotionAttempt, Long> {
    fun findByCampaignIdAndUserIdAndClientAttemptId(
        campaignId: Long,
        userId: Long,
        clientAttemptId: String,
    ): PromotionAttempt?

    fun findFirstByCampaignIdAndUserIdAndStatusOrderByStartedAtDescIdDesc(
        campaignId: Long,
        userId: Long,
        status: PromotionAttemptStatus,
    ): PromotionAttempt?

    fun countByCampaignIdAndUserIdAndStartedAtGreaterThanEqual(
        campaignId: Long,
        userId: Long,
        since: Instant,
    ): Long

    fun countByCampaignId(campaignId: Long): Long

    fun countByCampaignIdAndStatus(
        campaignId: Long,
        status: PromotionAttemptStatus,
    ): Long
}

interface PromotionStepRepository : JpaRepository<PromotionStep, Long> {
    fun findByAttemptIdAndClientStepId(
        attemptId: Long,
        clientStepId: String,
    ): PromotionStep?

    fun findAllByAttemptIdOrderByStepNumberAsc(attemptId: Long): List<PromotionStep>
}

/** What one tier of a campaign has issued so far. */
interface TierIssueCount {
    fun getTier(): String

    fun getKind(): String

    fun getIssued(): Long

    fun getFallbacks(): Long

    fun getPaidUsd(): BigDecimal?

    fun getCredits(): Long?
}

/** One line of a campaign's winners feed. */
interface WinnerRow {
    fun getNickname(): String

    /** Whether the winner opted in to being named (`show_in_promo_winners`). */
    fun getShown(): Boolean

    fun getTier(): String

    fun getPaidUsd(): BigDecimal

    fun getCredits(): Int?

    fun getWonAt(): Date
}

interface PromotionPrizeRepository : JpaRepository<PromotionPrize, Long> {
    fun countByCampaignIdAndTierAndKind(
        campaignId: Long,
        tier: PrizeTier,
        kind: PrizeKind,
    ): Long

    fun findAllByAttemptId(attemptId: Long): List<PromotionPrize>

    fun findByStepId(stepId: Long): List<PromotionPrize>

    @Query(
        value = """
        select p.tier as tier,
               p.kind as kind,
               count(*) as issued,
               count(*) filter (where p.fallback_reason is not null) as fallbacks,
               coalesce(sum(p.paid_amount_usd), 0) as paidUsd,
               coalesce(sum(p.credits), 0) as credits
          from promotion_prizes p
         where p.campaign_id = :campaignId
         group by p.tier, p.kind
        """,
        nativeQuery = true,
    )
    fun issuedByTier(
        @Param("campaignId") campaignId: Long,
    ): List<TierIssueCount>

    /**
     * The newest promoted pieces, for the public feed. Gifts are left out: the
     * feed is for promotions, and a gift on every third step would drown them.
     */
    @Query(
        value = """
        select u.nickname as nickname,
               coalesce(s.show_in_promo_winners, false) as shown,
               p.tier as tier,
               p.paid_amount_usd as paidUsd,
               p.credits as credits,
               p.created_at as wonAt
          from promotion_prizes p
          join users u on u.id = p.user_id
          left join user_settings s on s.user_id = p.user_id
         where p.campaign_id = :campaignId
           and p.tier <> 'GIFT'
         order by p.created_at desc, p.id desc
         limit :limit
        """,
        nativeQuery = true,
    )
    fun recentWinners(
        @Param("campaignId") campaignId: Long,
        @Param("limit") limit: Int,
    ): List<WinnerRow>
}

/** A finished round of the player's inside a campaign window, with what decides whether it counts. */
interface PromotionRoundRow {
    fun getGameId(): String

    fun getRoundNumber(): Int

    fun getOpponentId(): Long

    fun getHalfMoves(): Int

    fun getBet(): BigDecimal?

    fun getGameType(): String?

    fun getAnnulled(): Boolean

    fun getOpponentService(): Boolean
}

/**
 * The player's finished rounds in a window, read off `game_rounds` — never
 * `games`, which holds only the series' current round (EG-490).
 *
 * Seats come from the round itself (EG-501). Bound to [PromotionCampaign] only
 * so Spring Data has an entity to hang the repository on.
 */
interface PromotionRoundRepository : JpaRepository<PromotionCampaign, Long> {
    @Query(
        value = """
        select x.game_id as gameId,
               x.round_number as roundNumber,
               x.opponent_id as opponentId,
               x.half_moves as halfMoves,
               x.bet as bet,
               x.game_type as gameType,
               x.annulled as annulled,
               exists (
                   select 1 from user_roles ur
                    where ur.user_id = x.opponent_id and ur.roles = 'SERVICE'
               ) as opponentService
          from (
              select r.game_id, r.number as round_number, r.black_player_id as opponent_id, r.half_moves,
                     l.bet, l.type as game_type, r.annulled_by_case_id is not null as annulled, r.ended_at
                from game_rounds r
                join lobby l on l.id = r.game_id
               where r.white_player_id = :userId
                 and r.black_player_id is not null
                 and r.black_player_id <> :userId
                 and r.status in (:statuses)
                 and r.ended_at >= :since and r.ended_at < :until
              union all
              select r.game_id, r.number, r.white_player_id, r.half_moves,
                     l.bet, l.type, r.annulled_by_case_id is not null, r.ended_at
                from game_rounds r
                join lobby l on l.id = r.game_id
               where r.black_player_id = :userId
                 and r.white_player_id is not null
                 and r.white_player_id <> :userId
                 and r.status in (:statuses)
                 and r.ended_at >= :since and r.ended_at < :until
          ) x
         order by x.ended_at, x.game_id, x.round_number
        """,
        nativeQuery = true,
    )
    fun finishedRounds(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
        @Param("since") since: Instant,
        @Param("until") until: Instant,
    ): List<PromotionRoundRow>
}

/**
 * The promotion rows a decision has to read under their row lock.
 *
 * Every write to a row read through here is `saveAndFlush`ed. The refresh
 * re-reads the database, and an update still pending in the same transaction
 * — a gift's budget before the promotion paid on the same step — would be
 * read over and lost.
 */
interface PromotionRowLock {
    /**
     * The campaign locked until the transaction ends, read once the lock is
     * granted. Every cash prize is issued under it, so two draws at once can
     * neither pass the budget nor a tier's cap; an admin closing the campaign
     * takes it too.
     */
    fun findCampaignForUpdate(id: Long): PromotionCampaign?

    /**
     * The player's participant row, locked: two starts at once by one player
     * queue here, and the second sees the pawn the first spent.
     */
    fun findParticipantForUpdate(id: Long): PromotionParticipant?

    /**
     * The attempt, locked: two steps at once on one pawn queue here, so it
     * never moves twice from the same rank.
     */
    fun findAttemptForUpdate(id: Long): PromotionAttempt?
}

class PromotionRowLockImpl(
    @PersistenceContext private val entityManager: EntityManager,
) : PromotionRowLock {
    override fun findCampaignForUpdate(id: Long): PromotionCampaign? =
        entityManager.find(PromotionCampaign::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }

    override fun findParticipantForUpdate(id: Long): PromotionParticipant? =
        entityManager.find(PromotionParticipant::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }

    override fun findAttemptForUpdate(id: Long): PromotionAttempt? =
        entityManager.find(PromotionAttempt::class.java, id)?.also {
            entityManager.lock(it, LockModeType.PESSIMISTIC_WRITE)
            entityManager.refresh(it)
        }
}
