package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.util.Date
import java.util.Optional

/**
 * In-memory stand-ins for the repositories [SponsorService] touches.
 *
 * Written out rather than stubbed, for the reason `ResponsibleFakes` gives: the
 * service reads back what it just wrote — `setBilling` clears one flag and then
 * reads the members again — and a stub answering the same thing every time
 * would let a broken write pass. Each delegates the JpaRepository surface it
 * never touches to a mock.
 *
 * Ids are assigned on save through the entity constructors rather than a
 * `withId` helper, because the hand-written `copy` extensions deliberately do
 * not take an id: nothing in production may reassign one.
 */
class FakeSponsorRepository : SponsorRepository by mock(SponsorRepository::class.java) {
    private val rows = mutableMapOf<Long, Sponsor>()
    private var nextId = 1L

    fun all(): List<Sponsor> = rows.values.sortedBy { it.id }

    override fun findBySlug(slug: String): Sponsor? = rows.values.firstOrNull { it.slug == slug }

    override fun existsBySlug(slug: String): Boolean = findBySlug(slug) != null

    override fun findById(id: Long): Optional<Sponsor> = Optional.ofNullable(rows[id])

    /** The brands locked so far, in order: the row lock itself is the database's (EG-605). */
    val locked = mutableListOf<Long>()

    /**
     * What commits while this request waits for the lock, run just before it
     * is granted. The real thing is another transaction committing and the
     * refresh under the lock reading it; here it is a save the locked read
     * then sees.
     */
    var onLock: (() -> Unit)? = null

    override fun findByIdForUpdate(id: Long): Sponsor? {
        onLock?.invoke()

        return rows[id]?.also { locked += id }
    }

    override fun <S : Sponsor> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorMemberRepository(
    /**
     * Reads re-resolve the brand through here, because a request reads
     * committed state: `close()` saves a new [Sponsor] instance, and a member
     * row holding the pre-close one would report a stale status. Leaving that
     * unmodelled would let "a closed brand drops off the picker" pass for the
     * wrong reason.
     */
    private val sponsors: FakeSponsorRepository? = null,
) : SponsorMemberRepository by mock(SponsorMemberRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorMember>()
    private var nextId = 1L

    fun all(): List<SponsorMember> = rows.values.sortedBy { it.id }

    override fun findAllBySponsorId(sponsorId: Long): List<SponsorMember> =
        rows.values.filter { it.sponsor.id == sponsorId }.sortedBy { it.id }.map(::fresh)

    override fun findBySponsorIdAndUserId(sponsorId: Long, userId: Long): SponsorMember? =
        rows.values.firstOrNull { it.sponsor.id == sponsorId && it.user.id == userId }?.let(::fresh)

    override fun findBySponsorIdAndIsBillingTrue(sponsorId: Long): SponsorMember? =
        rows.values.firstOrNull { it.sponsor.id == sponsorId && it.isBilling }?.let(::fresh)

    override fun countBySponsorId(sponsorId: Long): Long =
        rows.values.count { it.sponsor.id == sponsorId }.toLong()

    override fun findAllByUserId(userId: Long): List<SponsorMember> =
        rows.values.filter { it.user.id == userId }.sortedBy { it.id }.map(::fresh)

    override fun findAllBySponsorIdAndRole(sponsorId: Long, role: SponsorRole): List<SponsorMember> =
        rows.values.filter { it.sponsor.id == sponsorId && it.role == role }.sortedBy { it.id }.map(::fresh)

    /** The row as a fresh transaction would load it. */
    private fun fresh(member: SponsorMember): SponsorMember {
        val current = sponsors?.findById(member.sponsor.id!!)?.orElse(null) ?: return member

        return SponsorMember(
            id = member.id,
            sponsor = current,
            user = member.user,
            role = member.role,
            isBilling = member.isBilling,
            invitedByUserId = member.invitedByUserId,
            acceptedAt = member.acceptedAt,
        )
    }

    override fun delete(entity: SponsorMember) {
        rows.remove(entity.id)
    }

    override fun <S : SponsorMember> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }

    override fun <S : SponsorMember> saveAndFlush(entity: S): S = save(entity)
}

class FakeSponsorAuditEventRepository :
    SponsorAuditEventRepository by mock(SponsorAuditEventRepository::class.java) {
    private val rows = mutableListOf<SponsorAuditEvent>()

    fun all(): List<SponsorAuditEvent> = rows.toList()

    fun actions(): List<String> = rows.map { it.action }

    override fun <S : SponsorAuditEvent> save(entity: S): S {
        rows.add(entity)

        return entity
    }
}

class FakeSponsorSettlementRepository :
    SponsorSettlementRepository by mock(SponsorSettlementRepository::class.java) {
    private val rows = mutableListOf<SponsorSettlement>()

    fun all(): List<SponsorSettlement> = rows.toList()

    override fun existsByTournamentId(tournamentId: String): Boolean =
        rows.any { it.tournamentId == tournamentId }

    override fun settledTournamentIds(ids: Collection<String>): List<String> =
        rows.map { it.tournamentId }.filter { ids.contains(it) }

    override fun <S : SponsorSettlement> save(entity: S): S {
        rows.add(entity)

        return entity
    }
}

class FakeSponsorCampaignRepository(
    /** The events, for the sweep's "a campaign without a term that holds events"; none when not given. */
    private val events: FakeSponsorCampaignEventRepository? = null,
) : SponsorCampaignRepository by mock(SponsorCampaignRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorCampaign>()
    private var nextId = 1L

    fun all(): List<SponsorCampaign> = rows.values.sortedBy { it.id }

    override fun findById(id: Long): Optional<SponsorCampaign> = Optional.ofNullable(rows[id])

    override fun findSponsorIdById(id: Long): Long? = rows[id]?.sponsor?.id

    override fun findIdsToSweep(
        status: SponsorCampaignStatus,
        now: Date,
    ): List<Long> =
        all()
            .filter { campaign ->
                val endsAt = campaign.endsAt

                campaign.status == status &&
                    (
                        endsAt?.let { !it.after(now) }
                            ?: (events?.findAllByCampaignId(campaign.id!!)?.isNotEmpty() == true)
                    )
            }.sortedWith(compareBy<SponsorCampaign, Date?>(nullsLast()) { it.endsAt }.thenBy { it.id })
            .map { it.id!! }

    override fun findAllBySponsorIdOrderByCreatedAtDescIdDesc(sponsorId: Long): List<SponsorCampaign> =
        rows.values
            .filter { it.sponsor.id == sponsorId }
            .sortedWith(compareByDescending<SponsorCampaign> { it.createdAt }.thenByDescending { it.id })

    // The conditional updates, as the database runs them (EG-532).
    override fun commitToMissions(
        id: Long,
        amount: BigDecimal,
    ): Int {
        val row = rows[id]?.takeIf { it.committedMissions + amount <= it.missionBudget } ?: return 0

        rows[id] = row.copy(committedMissions = row.committedMissions + amount)

        return 1
    }

    override fun releaseFromMissions(
        id: Long,
        amount: BigDecimal,
    ): Int {
        val row = rows[id] ?: return 0

        rows[id] = row.copy(committedMissions = (row.committedMissions - amount).max(BigDecimal.ZERO))

        return 1
    }

    // EG-552: the boost is committed by a conditional update too.
    override fun commitBoost(
        id: Long,
        boost: BigDecimal,
    ): Int {
        val row = rows[id]?.takeIf { it.committedBoost + boost <= it.prizeBoostBudget } ?: return 0

        rows[id] = row.copy(committedBoost = row.committedBoost + boost)

        return 1
    }

    // A save of an existing campaign leaves committed_boost as it stands
    // (updatable = false), as Hibernate does.
    override fun <S : SponsorCampaign> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored =
            (
                entity.id?.let { id -> rows[id]?.let { entity.copy(committedBoost = it.committedBoost) } ?: entity }
                    ?: entity.withId(nextId++)
            ) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorCampaignEventRepository :
    SponsorCampaignEventRepository by mock(SponsorCampaignEventRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorCampaignEvent>()
    private var nextId = 1L

    fun all(): List<SponsorCampaignEvent> = rows.values.sortedBy { it.id }

    override fun findTournamentIdsByCampaignId(campaignId: Long): List<String> =
        findAllByCampaignId(campaignId).map { it.tournamentId }

    override fun findAllByCampaignId(campaignId: Long): List<SponsorCampaignEvent> =
        rows.values.filter { it.campaign.id == campaignId }.sortedBy { it.id }

    override fun findByTournamentId(tournamentId: String): SponsorCampaignEvent? =
        rows.values.firstOrNull { it.tournamentId == tournamentId }

    override fun findAllByCampaignSponsorId(sponsorId: Long): List<SponsorCampaignEvent> =
        rows.values.filter { it.campaign.sponsor.id == sponsorId }.sortedBy { it.id }

    override fun delete(entity: SponsorCampaignEvent) {
        rows.remove(entity.id)
    }

    override fun <S : SponsorCampaignEvent> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorMissionRepository :
    SponsorMissionRepository by mock(SponsorMissionRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorMission>()
    private var nextId = 1L

    fun all(): List<SponsorMission> = rows.values.sortedBy { it.id }

    override fun findById(id: Long): Optional<SponsorMission> = Optional.ofNullable(rows[id])

    /** The missions locked so far, in order: the row lock itself is the database's (EG-624). */
    val locked = mutableListOf<Long>()

    override fun findByIdForUpdate(id: Long): SponsorMission? = rows[id]?.also { locked += id }

    override fun existsByCampaignIdAndRewardType(
        campaignId: Long,
        rewardType: MissionRewardType,
    ): Boolean = findAllByCampaignIdOrderByIdAsc(campaignId).any { it.rewardType == rewardType }

    override fun findAllByCampaignIdOrderByIdAsc(campaignId: Long): List<SponsorMission> =
        rows.values.filter { it.campaign.id == campaignId }.sortedBy { it.id }

    override fun findAllByTournamentIdAndStatus(
        tournamentId: String,
        status: SponsorMissionStatus,
    ): List<SponsorMission> =
        rows.values.filter { it.tournamentId == tournamentId && it.status == status }.sortedBy { it.id }

    override fun findAllByTemplateAndStatus(
        template: MissionTemplate,
        status: SponsorMissionStatus,
    ): List<SponsorMission> =
        rows.values.filter { it.template == template && it.status == status }.sortedBy { it.id }

    // The conditional updates, as the database runs them (EG-532).
    override fun promise(
        id: Long,
        reward: BigDecimal,
    ): Int =
        update(id, { it.totalBudget - it.paid - it.committed >= reward }) {
            it.copy(committed = it.committed + reward)
        }

    override fun pay(
        id: Long,
        amount: BigDecimal,
    ): Int =
        update(id, { it.paid + it.refunded + amount <= it.totalBudget }) {
            it.copy(paid = it.paid + amount, committed = (it.committed - amount).max(BigDecimal.ZERO))
        }

    override fun markExhausted(id: Long): Int =
        update(id, { it.status == SponsorMissionStatus.ACTIVE }) {
            it.copy(status = SponsorMissionStatus.EXHAUSTED)
        }

    override fun activateDrafts(campaignId: Long): Int =
        rows.values
            .filter { it.campaign.id == campaignId }
            .sumOf { mission ->
                update(mission.id!!, { it.status == SponsorMissionStatus.DRAFT }) {
                    it.copy(status = SponsorMissionStatus.ACTIVE)
                }
            }

    /** The row as it stands, which is what the query reads: never the instance a caller holds. */
    override fun findFundById(id: Long): SponsorMissionFund? =
        rows[id]?.let { row ->
            object : SponsorMissionFund {
                override fun getTotalBudget() = row.totalBudget

                override fun getPaid() = row.paid

                override fun getCommitted() = row.committed

                override fun getStatus() = row.status
            }
        }

    override fun end(id: Long): Int =
        update(id, { !it.status.isTerminal }) {
            it.copy(
                status = SponsorMissionStatus.ENDED,
                refunded = (it.totalBudget - it.paid).max(BigDecimal.ZERO),
                committed = BigDecimal.ZERO,
            )
        }

    private fun update(
        id: Long,
        where: (SponsorMission) -> Boolean,
        set: (SponsorMission) -> SponsorMission,
    ): Int {
        val row = rows[id]?.takeIf(where) ?: return 0

        rows[id] = set(row)

        return 1
    }

    override fun <S : SponsorMission> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorMissionClaimRepository :
    SponsorMissionClaimRepository by mock(SponsorMissionClaimRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorMissionClaim>()
    private var nextId = 1L

    fun all(): List<SponsorMissionClaim> = rows.values.sortedBy { it.id }

    override fun findById(id: Long): Optional<SponsorMissionClaim> = Optional.ofNullable(rows[id])

    override fun findByMissionIdAndUserIdAndPeriod(
        missionId: Long,
        userId: Long,
        period: java.time.LocalDate,
    ): SponsorMissionClaim? = rows.values.firstOrNull {
        it.mission.id == missionId && it.userId == userId && it.period == period
    }

    override fun findAllByMissionId(missionId: Long): List<SponsorMissionClaim> =
        rows.values.filter { it.mission.id == missionId }.sortedBy { it.id }

    override fun findAllByUserIdAndStateIn(
        userId: Long,
        states: Collection<MissionClaimState>,
    ): List<SponsorMissionClaim> =
        rows.values.filter { it.userId == userId && states.contains(it.state) }.sortedBy { it.id }

    override fun countByMissionIdAndState(missionId: Long, state: MissionClaimState): Long =
        rows.values.count { it.mission.id == missionId && it.state == state }.toLong()

    /** The conditional update, modelled — zero means somebody else got there. */
    override fun markPaid(id: Long, paidAt: java.util.Date): Int {
        val row = rows[id] ?: return 0

        if (row.state != MissionClaimState.CLAIMABLE) return 0

        rows[id] = row.copy(state = MissionClaimState.PAID, paidAt = paidAt)

        return 1
    }

    override fun openHolderIds(missionId: Long): List<Long> =
        rows.values
            .filter { it.mission.id == missionId }
            .filter { it.state == MissionClaimState.ACTIVE || it.state == MissionClaimState.CLAIMABLE }
            .map { it.userId }
            .distinct()
            .sorted()

    override fun <S : SponsorMissionClaim> save(entity: S): S {
        // The unique constraint, modelled: the service relies on the database
        // to settle a race, so a fake that let a duplicate through would prove
        // the wrong thing.
        val clash = rows.values.firstOrNull {
            it.id != entity.id &&
                it.mission.id == entity.mission.id &&
                it.userId == entity.userId &&
                it.period == entity.period
        }

        if (clash != null) {
            throw org.springframework.dao.DataIntegrityViolationException("uq_sponsor_mission_claims_player_period")
        }

        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorConsentRepository :
    SponsorConsentRepository by mock(SponsorConsentRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorConsent>()
    private var nextId = 1L

    fun all(): List<SponsorConsent> = rows.values.sortedBy { it.id }

    override fun findById(id: Long): Optional<SponsorConsent> = Optional.ofNullable(rows[id])

    override fun findByUserIdAndSponsorIdAndPurpose(
        userId: Long,
        sponsorId: Long,
        purpose: SponsorConsentPurpose,
    ): SponsorConsent? = rows.values.firstOrNull {
        it.userId == userId && it.sponsorId == sponsorId && it.purpose == purpose
    }

    override fun findAllByUserIdOrderByGrantedAtDescIdDesc(userId: Long): List<SponsorConsent> =
        rows.values
            .filter { it.userId == userId }
            .sortedWith(compareByDescending<SponsorConsent> { it.grantedAt }.thenByDescending { it.id })

    override fun findAllBySponsorIdAndWithdrawnAtIsNull(sponsorId: Long): List<SponsorConsent> =
        rows.values.filter { it.sponsorId == sponsorId && it.withdrawnAt == null }.sortedBy { it.id }

    override fun findAllByUserIdAndPurposeAndWithdrawnAtIsNull(
        userId: Long,
        purpose: SponsorConsentPurpose,
    ): List<SponsorConsent> =
        rows.values.filter { it.userId == userId && it.purpose == purpose && it.withdrawnAt == null }.sortedBy { it.id }

    override fun <S : SponsorConsent> save(entity: S): S {
        // One person agrees to one thing for one brand once. A second row would
        // turn a history of toggles into a history of consents.
        val clash = rows.values.firstOrNull {
            it.id != entity.id &&
                it.userId == entity.userId &&
                it.sponsorId == entity.sponsorId &&
                it.purpose == entity.purpose
        }

        if (clash != null) {
            throw org.springframework.dao.DataIntegrityViolationException("uq_sponsor_consents_purpose")
        }

        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorQuizRepository :
    SponsorQuizRepository by mock(SponsorQuizRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorQuiz>()
    private var nextId = 1L

    fun all(): List<SponsorQuiz> = rows.values.sortedBy { it.id }

    override fun findById(id: Long): Optional<SponsorQuiz> = Optional.ofNullable(rows[id])

    /** How the quizzes were read: one mission at a time, or many in one query. */
    var singleReads = 0
        private set
    var batchReads = 0
        private set

    override fun findByMissionId(missionId: Long): SponsorQuiz? {
        singleReads++

        return rows.values.firstOrNull { it.mission.id == missionId }
    }

    override fun findAllByStatus(status: SponsorQuizStatus): List<SponsorQuiz> =
        rows.values.filter { it.status == status }.sortedBy { it.id }

    /**
     * The same rows. In production this one fetches the brand chain in the
     * query rather than lazily per row (EG-629); a fake has nothing lazy, so
     * the only difference it can carry is the name.
     */
    override fun findPendingWithBrand(status: SponsorQuizStatus): List<SponsorQuiz> = findAllByStatus(status)

    override fun findAllByMissionIdIn(missionIds: Collection<Long>): List<SponsorQuiz> {
        batchReads++

        return rows.values.filter { it.mission.id in missionIds }.sortedBy { it.id }
    }

    override fun <S : SponsorQuiz> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorQuizQuestionRepository :
    SponsorQuizQuestionRepository by mock(SponsorQuizQuestionRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorQuizQuestion>()
    private var nextId = 1L

    override fun findAllByQuizIdOrderByPositionAsc(quizId: Long): List<SponsorQuizQuestion> =
        rows.values.filter { it.quiz.id == quizId }.sortedBy { it.position }

    override fun deleteAllByQuizId(quizId: Long) {
        rows.values.filter { it.quiz.id == quizId }.forEach { rows.remove(it.id) }
    }

    override fun <S : SponsorQuizQuestion> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorPromoCodeRepository :
    SponsorPromoCodeRepository by mock(SponsorPromoCodeRepository::class.java) {
    private val rows = mutableMapOf<Long, SponsorPromoCode>()
    private var nextId = 1L

    fun all(): List<SponsorPromoCode> = rows.values.sortedBy { it.id }

    override fun findById(id: Long): Optional<SponsorPromoCode> = Optional.ofNullable(rows[id])

    override fun findAllByMissionId(missionId: Long): List<SponsorPromoCode> =
        rows.values.filter { it.mission.id == missionId }.sortedBy { it.id }

    override fun findByMissionIdAndClaimedByUserId(missionId: Long, userId: Long): SponsorPromoCode? =
        rows.values.firstOrNull { it.mission.id == missionId && it.claimedByUserId == userId }

    override fun findFirstByMissionIdAndClaimedByUserIdIsNullOrderByIdAsc(missionId: Long): SponsorPromoCode? =
        rows.values.filter { it.mission.id == missionId && it.claimedByUserId == null }.minByOrNull { it.id!! }

    override fun countByMissionIdAndClaimedByUserIdIsNull(missionId: Long): Long =
        rows.values.count { it.mission.id == missionId && it.claimedByUserId == null }.toLong()

    override fun countByMissionId(missionId: Long): Long =
        rows.values.count { it.mission.id == missionId }.toLong()

    override fun <S : SponsorPromoCode> save(entity: S): S {
        // The unique index, modelled: one player takes at most one code from a
        // mission, and the service leans on the database to settle the race.
        val clash = rows.values.firstOrNull {
            it.id != entity.id &&
                it.mission.id == entity.mission.id &&
                entity.claimedByUserId != null &&
                it.claimedByUserId == entity.claimedByUserId
        }

        if (clash != null) {
            throw org.springframework.dao.DataIntegrityViolationException("uq_sponsor_promo_codes_player")
        }

        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeSponsorVisitRepository :
    SponsorVisitRepository by mock(SponsorVisitRepository::class.java) {
    private val rows = mutableListOf<SponsorVisit>()

    fun all(): List<SponsorVisit> = rows.toList()

    override fun countBySponsorIdAndKind(sponsorId: Long, kind: SponsorVisitKind): Long =
        rows.count { it.sponsorId == sponsorId && it.kind == kind }.toLong()

    override fun dailyCounts(
        sponsorId: Long,
        kind: SponsorVisitKind,
        from: java.time.LocalDate,
    ): List<SponsorVisitDayRow> =
        rows
            .filter { it.sponsorId == sponsorId && it.kind == kind && !it.day.isBefore(from) }
            .groupBy { it.day }
            .entries
            .sortedBy { it.key }
            .map { (day, visits) -> FakeVisitDayRow(day, visits.size.toLong()) }

    override fun <S : SponsorVisit> save(entity: S): S {
        // The unique constraint, modelled: the service relies on the insert
        // failing for a repeat, and a fake that accepts everything would let a
        // broken dedup pass.
        val isDuplicate = rows.any {
            it.sponsorId == entity.sponsorId &&
                it.kind == entity.kind &&
                it.visitorKey == entity.visitorKey &&
                it.day == entity.day
        }

        if (isDuplicate) throw IllegalStateException("uq_sponsor_visits")

        rows.add(entity)

        return entity
    }
}

class FakeVisitDayRow(private val day: java.time.LocalDate, private val total: Long) :
    SponsorVisitDayRow {
    override fun getDay(): java.time.LocalDate = day

    override fun getTotal(): Long = total
}

/** One settings row per account, or none — the brand page's only read of it. */
class FakeUserSettingsRepository : UserSettingsRepository by mock(UserSettingsRepository::class.java) {
    private val rows = mutableMapOf<Long, UserSettings>()

    fun add(settings: UserSettings): UserSettings {
        rows[settings.userId] = settings

        return settings
    }

    override fun findByUserId(userId: Long): UserSettings? = rows[userId]
}

class FakeUserRepository : UserRepository by mock(UserRepository::class.java) {
    private val rows = mutableMapOf<Long, User>()

    fun add(user: User): User {
        rows[user.id!!] = user

        return user
    }

    override fun findById(id: Long): Optional<User> = Optional.ofNullable(rows[id])

    override fun findAllById(ids: Iterable<Long>): List<User> = ids.mapNotNull { rows[it] }

    override fun findByNickname(nickname: String): User? = rows.values.firstOrNull { it.nickname == nickname }
}

/** A confirmed, ordinary account — the only kind that may own or bill a brand. */
fun testUser(
    id: Long,
    nickname: String = "player$id",
    emailConfirmedAt: Date? = Date(),
): User = User(
    id = id,
    email = "$nickname@example.com",
    nickname = nickname,
    roles = listOf(UserRole.USER),
    enabled = true,
    emailConfirmedAt = emailConfirmedAt,
)

private fun Sponsor.withId(id: Long): Sponsor = Sponsor(
    id = id,
    slug = slug,
    name = name,
    legalName = legalName,
    about = about,
    category = category,
    status = status,
    logoUrl = logoUrl,
    accent = accent,
    website = website,
    headquarters = headquarters,
    perkCode = perkCode,
    perkDescription = perkDescription,
    perkValidUntil = perkValidUntil,
    verifiedAt = verifiedAt,
    sponsorSince = sponsorSince,
    closedAt = closedAt,
)

private fun SponsorMember.withId(id: Long): SponsorMember = SponsorMember(
    id = id,
    sponsor = sponsor,
    user = user,
    role = role,
    isBilling = isBilling,
    invitedByUserId = invitedByUserId,
    acceptedAt = acceptedAt,
)

private fun SponsorCampaign.withId(id: Long): SponsorCampaign = SponsorCampaign(
    id = id,
    sponsor = sponsor,
    name = name,
    status = status,
    prizeBoostBudget = prizeBoostBudget,
    feeAmount = feeAmount,
    missionBudget = missionBudget,
    committedMissions = committedMissions,
    committedBoost = committedBoost,
    spentBoost = spentBoost,
    refundedBoost = refundedBoost,
    fundedByUserId = fundedByUserId,
    fundedAt = fundedAt,
    settledAt = settledAt,
    packageId = packageId,
    endsAt = endsAt,
)

private fun SponsorCampaignEvent.withId(id: Long): SponsorCampaignEvent = SponsorCampaignEvent(
    id = id,
    campaign = campaign,
    tournamentId = tournamentId,
    boost = boost,
    escrowedAt = escrowedAt,
    paidAmount = paidAmount,
    refundedAmount = refundedAmount,
)

private fun SponsorMission.withId(id: Long): SponsorMission = SponsorMission(
    id = id,
    campaign = campaign,
    tournamentId = tournamentId,
    template = template,
    status = status,
    rewardType = rewardType,
    rewardAmount = rewardAmount,
    threshold = threshold,
    capPerPlayer = capPerPlayer,
    capPerDay = capPerDay,
    totalBudget = totalBudget,
    paid = paid,
    committed = committed,
    refunded = refunded,
    minReputation = minReputation,
    minAccountAgeDays = minAccountAgeDays,
    requiresJoinedEvent = requiresJoinedEvent,
    expiresAt = expiresAt,
)

private fun SponsorMissionClaim.withId(id: Long): SponsorMissionClaim = SponsorMissionClaim(
    id = id,
    mission = mission,
    userId = userId,
    period = period,
    state = state,
    progress = progress,
    amount = amount,
    becameClaimableAt = becameClaimableAt,
    paidAt = paidAt,
    expiredAt = expiredAt,
)

private fun SponsorPromoCode.withId(id: Long): SponsorPromoCode = SponsorPromoCode(
    id = id,
    mission = mission,
    code = code,
    claimedByUserId = claimedByUserId,
    claimedAt = claimedAt,
)

private fun SponsorQuiz.withId(id: Long): SponsorQuiz = SponsorQuiz(
    id = id,
    mission = mission,
    title = title,
    status = status,
    passScore = passScore,
    reviewNote = reviewNote,
    reviewedAt = reviewedAt,
    reviewedByUserId = reviewedByUserId,
)

private fun SponsorQuizQuestion.withId(id: Long): SponsorQuizQuestion = SponsorQuizQuestion(
    id = id,
    quiz = quiz,
    position = position,
    prompt = prompt,
    options = options,
    correctIndex = correctIndex,
)

private fun SponsorConsent.withId(id: Long): SponsorConsent = SponsorConsent(
    id = id,
    userId = userId,
    sponsorId = sponsorId,
    campaignId = campaignId,
    missionId = missionId,
    purpose = purpose,
    shares = shares,
    text = text,
    textVersion = textVersion,
    grantedAt = grantedAt,
    withdrawnAt = withdrawnAt,
    evidence = evidence,
)

/**
 * The daily aggregate, modelled as the upsert does it: one row per brand,
 * placement, kind and day, bumped in place.
 */
class FakeSponsorPlacementStatRepository :
    SponsorPlacementStatRepository by mock(SponsorPlacementStatRepository::class.java) {
    private val rows = mutableMapOf<List<Any>, SponsorPlacementStat>()

    fun all(): List<SponsorPlacementStat> = rows.values.toList()

    override fun increment(
        sponsorId: Long,
        placement: String,
        kind: String,
        day: java.time.LocalDate,
    ): Int {
        val key = listOf(sponsorId, placement, kind, day)
        val total = (rows[key]?.total ?: 0L) + 1

        rows[key] =
            SponsorPlacementStat(
                sponsorId = sponsorId,
                placement = SponsorBeaconPlacement.valueOf(placement),
                kind = SponsorBeaconKind.valueOf(kind),
                day = day,
                total = total,
            )

        return 1
    }

    override fun totalOf(
        sponsorId: Long,
        kind: SponsorBeaconKind,
    ): Long = rows.values.filter { it.sponsorId == sponsorId && it.kind == kind }.sumOf { it.total }
}
