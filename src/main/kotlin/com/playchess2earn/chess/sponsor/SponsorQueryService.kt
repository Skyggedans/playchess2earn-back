package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.sponsor.dto.SponsorBudgetDto
import com.playchess2earn.chess.sponsor.dto.SponsorDashboardDto
import com.playchess2earn.chess.sponsor.dto.SponsorPersonDto
import com.playchess2earn.chess.sponsor.dto.SponsorPublicDto
import com.playchess2earn.chess.sponsor.dto.SponsorStatsDto
import com.playchess2earn.chess.sponsor.dto.SponsorTournamentRowDto
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * Assembles what the public brand page renders.
 *
 * Split from [SponsorService] because the read side and the write side answer
 * to different pressures: this one is unauthenticated, cacheable and fans out
 * across modules, while the other is transactional and guards every call.
 *
 * Every number here is exact. There is no impressions figure and no
 * click-through rate on this page or on the brand's dashboard, because nothing
 * in this backend counts a render and a rate needs that denominator. Selling a
 * brand a KPI we cannot measure is the one thing a paid surface must not do.
 */
@Service
@Transactional(readOnly = true)
class SponsorQueryService(
    private val guard: SponsorGuard,
    private val mapper: SponsorMapper,
    private val memberRepository: SponsorMemberRepository,
    private val settlementRepository: SponsorSettlementRepository,
    private val tournamentQueryService: TournamentQueryService,
    private val properties: SponsorProperties,
    private val moneyProperties: MoneyProperties,
    private val analyticsService: SponsorAnalyticsService,
    private val userSettingsRepository: UserSettingsRepository,
    private val beaconService: SponsorBeaconService,
) {
    /**
     * The brand's dashboard.
     *
     * Every field is a count of a discrete event. Impressions and clicks are
     * the beacon's (EG-785); until the first impression there is no rate, and
     * [SponsorDashboardDto.reasonNoRate] says why in the payload — so the
     * absence is explained on the card where a brand notices it.
     */
    fun dashboard(slug: String, userId: Long): SponsorDashboardDto {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)
        val sponsorId = access.sponsor.id!!
        val spent = settlementRepository.totalPaidBySponsor(sponsorId) ?: BigDecimal.ZERO
        val reached = tournamentQueryService.sponsorPlayersReached(sponsorId)
        val beacons = beaconService.totals(sponsorId)
        val rate = beacons.clickThroughRate

        return SponsorDashboardDto(
            pageOpens = analyticsService.pageOpens(sponsorId),
            perkCopies = analyticsService.perkCopies(sponsorId),
            playersReached = reached,
            tournamentJoins = tournamentQueryService.sponsorEntries(sponsorId),
            tournamentsFunded = tournamentQueryService.sponsorRows(sponsorId).size,
            spent = spent,
            // Null rather than zero when there is nothing to divide: a cost per
            // player of 0.00 reads as "free", not as "no data yet".
            costPerPlayer = if (reached > 0 && spent > BigDecimal.ZERO) {
                spent.divide(BigDecimal(reached), 2, java.math.RoundingMode.HALF_UP)
            } else {
                null
            },
            dailyOpens = analyticsService.dailyOpens(sponsorId),
            reasonNoRate =
                if (rate == null) {
                    "Nothing of yours has been shown yet, so there is no click-through rate to publish."
                } else {
                    null
                },
            impressions = beacons.impressions,
            clicks = beacons.clicks,
            clickThroughRate = rate,
        )
    }
    /**
     * What the brand's money is doing, for its own dashboard.
     *
     * Read from two places on purpose: what is still *committed* comes from the
     * tournaments (the row is where the promise lives), and what was spent or
     * came back comes from the settlement receipts (the ledger is where the
     * movement lives). Netting them into one figure would answer neither
     * question a brand actually asks.
     */
    fun budget(slug: String, userId: Long): SponsorBudgetDto {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)
        val sponsorId = access.sponsor.id!!

        return SponsorBudgetDto(
            reserved = tournamentQueryService.sponsorOutstandingBoost(sponsorId),
            spent = settlementRepository.totalPaidBySponsor(sponsorId) ?: BigDecimal.ZERO,
            refunded = settlementRepository.totalRefundedBySponsor(sponsorId) ?: BigDecimal.ZERO,
            heldBy = memberRepository.findBySponsorIdAndIsBillingTrue(sponsorId)?.user?.nickname,
            moneyEnabled = properties.enforce && moneyProperties.enforce,
            maxEventBoost = properties.maxEventBoost,
            minEventBoost = properties.minEventBoost,
        )
    }
    fun publicPage(slug: String): SponsorPublicDto {
        val sponsor = guard.requirePublic(slug)
        val sponsorId = sponsor.id!!
        val rows = tournamentQueryService.sponsorRows(sponsorId)

        val live = rows.filter { it.status.isLive }
        // Newest-first suits the past; upcoming reads soonest-first, because it
        // is a list of things about to happen rather than a history.
        val upcoming = rows.filter { it.status == TournamentStatus.SCHEDULED }.sortedBy { it.startsAt }
        val past = rows.filter { it.status.isTerminal }

        return mapper.toPublicDto(sponsor).copy(
            stats = statsFor(sponsorId, rows),
            live = live.map(mapper::toRowDto),
            upcoming = upcoming.map(mapper::toRowDto),
            past = past.map(mapper::toRowDto),
            totalTournaments = rows.size,
            person = personFor(sponsorId),
        )
    }

    /**
     * The four headline numbers.
     *
     * [SponsorStatsDto.addedToPrizePools] counts only what actually reached a
     * winner, from the settlement receipts — not what was promised. A brand
     * that funded an event nobody entered did not add anything to a prize pool,
     * and the page should not say it did.
     */
    private fun statsFor(
        sponsorId: Long,
        rows: List<SponsorTournamentRow>,
    ): SponsorStatsDto = SponsorStatsDto(
        addedToPrizePools = settlementRepository.totalPaidBySponsor(sponsorId) ?: BigDecimal.ZERO,
        tournamentsSponsored = rows.size,
        playersReached = tournamentQueryService.sponsorPlayersReached(sponsorId),
        biggestPrizePool = rows.maxOfOrNull { it.pool } ?: BigDecimal.ZERO,
    )

    /** Null until somebody is billing — a brand mid-registration has nobody yet. */
    private fun personFor(sponsorId: Long): SponsorPersonDto? =
        memberRepository.findBySponsorIdAndIsBillingTrue(sponsorId)?.let {
            val user = it.user
            val userId = user.id!!

            SponsorPersonDto(
                userId = userId,
                nickname = user.nickname,
                name = listOfNotNull(user.firstName, user.lastName)
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .joinToString(" ")
                    .ifEmpty { null },
                avatarUrl = user.avatarUrl,
                role = it.role.name,
                acceptsMessages = acceptsMessages(userId),
            )
        }

    /**
     * Whether a visitor's message would get through, read exactly as
     * `friend`'s `DirectMessageAdapter` reads it: FRIENDS when the settings row
     * is missing, the entity default. A visitor is not a friend, so only
     * EVERYONE lets one through.
     */
    private fun acceptsMessages(userId: Long): Boolean =
        (userSettingsRepository.findByUserId(userId)?.messagePolicy ?: AudiencePolicy.FRIENDS) ==
            AudiencePolicy.EVERYONE
}
