package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.CampaignCheckDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignEventDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignUpdateDto
import com.playchess2earn.chess.sponsor.dto.SponsorTournamentRowDto
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.tournament.TournamentStatus
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * A campaign's life: composed, funded, run, closed.
 *
 * ### What a campaign is
 *
 * A named run of sponsorship with a prize-boost budget, and the events that
 * budget paid for. It exists so a brand can say "€20,000 across the spring
 * arenas" once instead of per event, and reconcile against that sentence
 * afterwards — which is why the four money columns travel separately rather
 * than netted into one.
 *
 * ### The states, and what escrow does at each
 *
 * - **DRAFT** — a name and a budget. Nothing is held; both are editable, and
 *   the campaign can be deleted by cancelling it. It may hold the brand's own
 *   upcoming events, added at no boost ([SponsorCampaignEventService]).
 * - **LIVE** — the platform's fee on the budget is escrowed against the billing
 *   member under [MoneyService.REF_SPONSORSHIP]. Events may be attached while
 *   budget remains: each one escrows its own boost at create, under the
 *   tournament's reference, and raises [SponsorCampaign.committedBoost].
 * - **COMPLETED** — every attached event has settled, and the term is over
 *   for a campaign with one. The fee is charged on what was actually
 *   **committed**, not on the budget, and the rest of the hold is released.
 * - **CANCELLED** — withdrawn while nothing it funded is still running. Same
 *   settlement as COMPLETED, so a campaign that committed nothing pays nothing.
 *   The events the brand added at no boost that have not started are taken
 *   out on the way, and are free for another campaign (EG-605).
 *
 * ### One lock for every writer
 *
 * Whatever changes a campaign or what it holds — an edit, the launch, adding
 * or taking out events, buying or taking out a mission, a receipt, the sweep,
 * a cancel, an event booked on the create path — first locks the brand's
 * `sponsors` row ([SponsorRepository.findByIdForUpdate]) and reads the
 * campaign after. Two of them at once then run one after the other, each
 * seeing what the other did; and as the brand's row comes before any balance
 * or campaign row they take, none of them can be holding one of those while
 * it waits for another that waits on it (EG-605).
 *
 * The campaign has no version, so a save writes back every column it read:
 * the status, who funded it, when. A launch that read the draft outside the
 * lock let a cancel save CANCELLED over it with nobody as the funder, and
 * the hold the launch had taken was never settled; an edit wrote the draft
 * back over a live campaign (EG-606).
 *
 * The entity's own note used to say the event set freezes at LIVE. It does not,
 * and cannot: tournaments are created one at a time and escrow their boost as
 * they are created, so a frozen set would mean funding events that do not exist
 * yet. The invariant that actually keeps the promise honest is
 * `committed <= budget`, and the database holds it
 * (`ck_sponsor_campaigns_committed`) rather than trusting this service to.
 *
 * ### Packages and terms
 *
 * A campaign may be opened on a self-serve package (EG-606), fixed at create.
 * The package's `minBudget` is a launch floor on prize boosts plus missions,
 * and its `periodDays`, when it has one, a term counted from the launch
 * (`ends_at`). Inside the term the campaign takes events and stays open
 * however they went: the brand bought the days. Once the term is over it
 * takes none, and closes as soon as nothing attached is still running —
 * [SponsorCampaignTermSchedule] sees to the ones no receipt will close. A
 * campaign without a term keeps the rule it always had: its last receipt
 * closes it.
 *
 * ### Why the fee is charged on committed, not budgeted
 *
 * A brand that promises 100k and spends 10k did not use 90k of anything. Fees
 * on unused budget would make the honest thing — budgeting generously and
 * committing carefully — the expensive one.
 */
@Service
class SponsorCampaignService(
    private val sponsorRepository: SponsorRepository,
    private val campaignRepository: SponsorCampaignRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val missionRepository: SponsorMissionRepository,
    private val missionService: MissionService,
    private val quizService: SponsorQuizService,
    private val memberRepository: SponsorMemberRepository,
    private val settlementRepository: SponsorSettlementRepository,
    private val auditRepository: SponsorAuditEventRepository,
    private val moneyService: MoneyService,
    private val guard: SponsorGuard,
    private val gates: SponsorGates,
    private val mapper: SponsorMapper,
    private val tournamentQueryService: TournamentQueryService,
    private val properties: SponsorProperties,
    private val moneyProperties: MoneyProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Transactional(readOnly = true)
    fun list(slug: String, userId: Long): List<SponsorCampaignDto> {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)

        return campaignRepository
            .findAllBySponsorIdOrderByCreatedAtDescIdDesc(access.sponsor.id!!)
            .map { toDto(it) }
    }

    @Transactional(readOnly = true)
    fun get(slug: String, userId: Long, campaignId: Long): SponsorCampaignDto {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)
        val campaign = require(access.sponsor.id!!, campaignId)
        val events = campaignEventRepository.findAllByCampaignId(campaignId)

        // Asked once for the whole list rather than per event, and unfiltered by
        // visibility: see `TournamentQueryService.rowsByIds`. The guard above is
        // what makes that safe. The same rows tell which events have settled.
        val found = rowsOf(events.map { it.tournamentId })
        val settled = settledIds(events, found)
        val holdingUp = holdingUp(events, settled, found)
        val rows = found.associate { it.id to mapper.toRowDto(it) }

        return toDto(
            campaign = campaign,
            events = events,
            settled = settled,
            rows = rows,
            launchBlockers = launchBlockers(access.sponsor, campaign, events, settled),
            closeBlockers = closeBlockers(campaign, holdingUp),
            blockingTournamentIds = holdingUp.map { it.tournamentId },
            checks = checks(access.sponsor, campaign),
        )
    }

    /**
     * Opens a draft. SPEND rather than EDIT_BRAND: a campaign is a spending
     * plan, and the roles that may not commit money may not write one either.
     */
    @Transactional
    fun create(slug: String, userId: Long, dto: SponsorCampaignCreateDto): SponsorCampaignDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)

        // Only a tier sold self-serve is bought here. An id the catalog does not
        // know and a tier that is a conversation (Title Partner) get the same
        // answer: neither is on sale through this endpoint.
        val packageId = dto.packageId?.let { id ->
            properties.packageOf(id)?.takeIf { it.selfServe }?.id
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "That package is not sold self-serve")
        }

        val budget = normalize(dto.prizeBoostBudget)
        val missions = normalize(dto.missionBudget)

        val saved = campaignRepository.save(
            SponsorCampaign(
                sponsor = access.sponsor,
                name = dto.name.trim(),
                status = SponsorCampaignStatus.DRAFT,
                prizeBoostBudget = budget,
                missionBudget = missions,
                feeAmount = properties.feeOn(budget.add(missions)),
                packageId = packageId,
            ),
        )

        audit(access.sponsor.id!!, userId, SponsorAuditEvent.CAMPAIGN_CREATED, "${saved.name} (${saved.id})")

        return toDto(saved)
    }

    /**
     * Editing is a DRAFT-only act — see [SponsorCampaignStatus.isEditable].
     * The package is not edited: it is fixed at create, and [SponsorCampaign.copy]
     * carries it.
     */
    @Transactional
    fun update(slug: String, userId: Long, campaignId: Long, dto: SponsorCampaignUpdateDto): SponsorCampaignDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)

        // Before the campaign is read: see "One lock for every writer". A
        // draft read before a launch committed would be saved back over it.
        lockBrand(access.sponsor.id!!)

        val campaign = require(access.sponsor.id!!, campaignId)

        if (!campaign.status.isEditable) {
            throw ApiException(HttpStatus.CONFLICT, "A ${campaign.status.name.lowercase()} campaign cannot be edited")
        }

        val budget = normalize(dto.prizeBoostBudget)
        val missions = normalize(dto.missionBudget)

        val saved = campaignRepository.save(
            campaign.copy(
                name = dto.name.trim(),
                prizeBoostBudget = budget,
                missionBudget = missions,
                feeAmount = properties.feeOn(budget.add(missions)),
            ),
        )

        audit(access.sponsor.id!!, userId, SponsorAuditEvent.CAMPAIGN_UPDATED, "${saved.name} (${saved.id})")

        return toDto(saved)
    }

    /**
     * Funds the campaign and opens it for events.
     *
     * The fee is held against whoever is billing **now**, and that person is
     * written onto the row: billing changes hands, and the balance that was
     * actually charged must not change with it.
     */
    @Transactional
    fun launch(slug: String, userId: Long, campaignId: Long): SponsorCampaignDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)

        // Before the campaign is read: see "One lock for every writer". A
        // cancel, an edit or a mission bought at the same moment finishes
        // first and is seen below, or waits and sees the campaign live.
        lockBrand(access.sponsor.id!!)

        val campaign = require(access.sponsor.id!!, campaignId)

        // The same predicates the detail endpoint reports, so a disabled button
        // and this refusal cannot disagree about whether a launch is possible.
        launchBlockers(access.sponsor, campaign).firstOrNull()?.let { throw refuse(it, access.sponsor, campaign) }

        val billing = memberRepository.findBySponsorIdAndIsBillingTrue(access.sponsor.id!!)!!
        val now = now()

        // A package with a term runs from this moment: after it the campaign
        // takes no more events, and closes once the ones it has settle.
        val endsAt = properties.packageOf(campaign.packageId)?.periodDays?.let { days ->
            Date.from(now.toInstant().plus(Duration.ofDays(days.toLong())))
        }

        // One hold covers both: the platform's fee, and the money missions will
        // pay out of. Missions drain it a claim at a time through
        // `MoneyService.payFromReserve`, and whatever is left comes back at
        // close — so there is exactly one escrow to get right, not two.
        val held = campaign.feeAmount.add(campaign.missionBudget)

        if (isMoneyOn && held > BigDecimal.ZERO) {
            moneyService.reserve(billing.user, MoneyService.REF_SPONSORSHIP, campaignId.toString(), held)
        }

        val saved = campaignRepository.save(
            campaign.copy(
                status = SponsorCampaignStatus.LIVE,
                fundedByUserId = billing.user.id,
                fundedAt = now,
                endsAt = endsAt,
            ),
        )

        // Missions open only now: one may not start paying before the escrow
        // behind it exists.
        missionService.activate(campaignId)

        audit(access.sponsor.id!!, userId, SponsorAuditEvent.CAMPAIGN_LAUNCHED, "${saved.name} (${saved.id})")

        return toDto(saved)
    }

    /**
     * Withdraws a campaign.
     *
     * Refused while an event the campaign funded is still running: cancelling
     * would have to mean either abandoning escrow the event still holds or
     * cancelling a tournament players have already entered, and neither is
     * this endpoint's decision to make.
     *
     * An event the brand added at no boost that has not started does not hold
     * it up (EG-605): the campaign holds none of its money, so it is taken out
     * and is free for another campaign, and its missions end with the rest of
     * the campaign's. One that has started still waits for its end.
     */
    @Transactional
    fun cancel(slug: String, userId: Long, campaignId: Long): SponsorCampaignDto {
        val access = guard.require(slug, userId, SponsorCapability.SPEND)

        // Before the campaign is read: see "One lock for every writer".
        lockBrand(access.sponsor.id!!)

        val campaign = require(access.sponsor.id!!, campaignId)
        val events = campaignEventRepository.findAllByCampaignId(campaignId)
        val found = rowsOf(events.map { it.tournamentId })
        val settled = settledIds(events, found)
        val holdingUp = holdingUp(events, settled, found)

        closeBlockers(campaign, holdingUp).firstOrNull()?.let { throw refuse(it, access.sponsor, campaign) }

        val takenOut = events.filter { !settled.contains(it.tournamentId) && !holdingUp.contains(it) }

        takenOut.forEach { event ->
            campaignEventRepository.delete(event)
            audit(
                access.sponsor.id!!,
                userId,
                SponsorAuditEvent.CAMPAIGN_EVENT_REMOVED,
                "${event.tournamentId} from ${campaign.name} (${campaign.id}), cancelled",
            )
        }

        val saved = settle(campaign, SponsorCampaignStatus.CANCELLED)

        audit(access.sponsor.id!!, userId, SponsorAuditEvent.CAMPAIGN_CANCELLED, "${saved.name} (${saved.id})")

        return toDto(saved, events - takenOut.toSet(), settled)
    }

    /**
     * Attaches one tournament to a live campaign, called from `tournament`
     * through [SponsorPort] inside the transaction that creates it.
     *
     * Synchronous, and not an event, for one reason: `committed_boost` has to
     * move in the same transaction as the escrow it accounts for. An event
     * would let the two drift, and the database check that keeps a campaign
     * from committing more than it promised would be guarding a stale number.
     *
     * Returns false rather than throwing when the campaign cannot take the
     * event, so the caller decides what a refusal means — which, on the create
     * path, is refusing the whole request.
     *
     * An event at no boost joins as well — with brand money off, every one
     * booked on the create path (EG-605). Nothing is escrowed for it, and its
     * row says so, as the rows the campaign builder adds do: the listener
     * books nothing for it, and it counts as settled once it ends.
     */
    @Transactional
    fun attachEvent(campaignId: Long, tournamentId: String, boost: BigDecimal): Boolean {
        val campaign = campaignRepository.findById(campaignId).orElse(null) ?: return false

        // Live, and inside its term when it has one: a Series campaign takes no
        // event on a day the brand did not buy.
        if (!campaign.takesEvents(now())) return false

        // The database decides whether the boost still fits, under the row's
        // lock: two tournaments attached at once both read the same total, and
        // a read-then-save lost one of the boosts (EG-552).
        if (campaignRepository.commitBoost(campaignId, boost) == 0) return false

        campaignEventRepository.save(
            SponsorCampaignEvent(
                campaign = campaign,
                tournamentId = tournamentId,
                boost = boost,
                escrowedAt = if (boost.signum() > 0) Date() else null,
            ),
        )

        return true
    }

    /**
     * What is left of the budget of a campaign that takes events, or null when
     * there is no such campaign of this brand, or it takes none — not live, or
     * past its term. The tournament create path reads null as "not live"
     * (`SPONSOR_CAMPAIGN_NOT_LIVE`).
     */
    @Transactional(readOnly = true)
    fun remainingBudget(sponsorId: Long, campaignId: Long): BigDecimal? {
        val campaign = campaignRepository.findById(campaignId).orElse(null) ?: return null

        if (campaign.sponsor.id != sponsorId) return null
        if (!campaign.takesEvents(now())) return null

        return campaign.prizeBoostBudget.subtract(campaign.committedBoost).max(BigDecimal.ZERO)
    }

    /**
     * Whether the term of this brand's campaign covers an event starting at
     * [startsAt] (EG-627). False for a campaign that is not this brand's, as
     * [remainingBudget] answers null for it: the id space is no oracle.
     *
     * Asked after [remainingBudget] on the create path, so a campaign that is
     * not running is told as such rather than blamed on the event's date.
     */
    @Transactional(readOnly = true)
    fun termCoversEventStarting(
        sponsorId: Long,
        campaignId: Long,
        startsAt: Instant,
    ): Boolean {
        val campaign = campaignRepository.findById(campaignId).orElse(null) ?: return false

        if (campaign.sponsor.id != sponsorId) return false

        return campaign.startsInsideTerm(Date.from(startsAt))
    }

    /**
     * Closes a campaign whose events have settled.
     *
     * Called from [SponsorSettlementListener] on each receipt, and by
     * [SponsorCampaignTermSchedule] for a campaign past its term, rather than
     * by a person: nobody decides a campaign is over.
     *
     * Without a term the last receipt does — or the sweep, once every event
     * it holds has ended, since an event that ended with no sponsor money
     * never sends a receipt (EG-605). A campaign with no events at all is left
     * alone: it is still open for its first one.
     *
     * With a term the term does. Before it ends the campaign stays open however
     * its events went: the brand bought the days, and another event may still
     * join. Once it has ended the campaign closes as soon as nothing attached
     * is still running — including when nothing was ever attached, or a Series
     * campaign nobody used would hold its fee and mission money for ever.
     *
     * Under the brand's row lock, with the campaign read after it: a receipt
     * and the sweep, or the last two receipts, close it once, on totals that
     * count both, and an event being added waits for the close or is seen by it.
     */
    @Transactional
    fun completeIfSettled(campaignId: Long) {
        lockBrand(campaignRepository.findSponsorIdById(campaignId) ?: return)

        val campaign = campaignRepository.findById(campaignId).orElse(null) ?: return

        if (campaign.status != SponsorCampaignStatus.LIVE) return

        val endsAt = campaign.endsAt

        if (endsAt != null && now().before(endsAt)) return

        val events = campaignEventRepository.findAllByCampaignId(campaignId)

        val settled = settledIds(events)

        if (events.any { !settled.contains(it.tournamentId) }) return
        if (events.isEmpty() && endsAt == null) return

        val saved = settle(campaign, SponsorCampaignStatus.COMPLETED)

        audit(campaign.sponsor.id!!, null, SponsorAuditEvent.CAMPAIGN_COMPLETED, "${saved.name} (${saved.id})")
    }

    /**
     * The live campaigns [SponsorCampaignTermSchedule] hands to
     * [completeIfSettled] one at a time: those whose term is over, and those
     * without a term that hold events (EG-605). The second kind usually closes
     * on its last receipt, but an event that ended with no sponsor money never
     * sends one, and nothing else would close it. A live campaign without a
     * term or events is still waiting for its first and is not among them.
     */
    @Transactional(readOnly = true)
    fun liveIdsToSweep(): List<Long> =
        campaignRepository
            .findAllToSweep(SponsorCampaignStatus.LIVE, now())
            .map { it.id!! }

    /**
     * Releases the fee hold and charges the fee actually due.
     *
     * One [MoneyService.settlePot] does both: it releases everything held under
     * the reference first, then books the net. A campaign that committed
     * nothing therefore gets its whole hold back and no ledger row, which is
     * the correct outcome for a draft that was launched and then thought better
     * of.
     */
    private fun settle(campaign: SponsorCampaign, status: SponsorCampaignStatus): SponsorCampaign {
        // Closed before the money is settled: an unclaimed reward must have
        // lapsed by the time the hold behind it is released, or the card would
        // offer a Claim button with nothing behind it.
        missionService.close(campaign.id!!)

        val funderId = campaign.fundedByUserId

        if (isMoneyOn && funderId != null) {
            // What the campaign actually used: the boosts it committed to
            // events, plus what its missions handed to players. Unspent mission
            // budget is no more chargeable than an uncommitted boost.
            val missionSpend = missionRepository
                .findAllByCampaignIdOrderByIdAsc(campaign.id!!)
                .fold(BigDecimal.ZERO) { total, mission -> total.add(mission.paid) }

            val due = properties.feeOn(campaign.committedBoost.add(missionSpend))

            moneyService.settlePot(
                referenceType = MoneyService.REF_SPONSORSHIP,
                referenceId = campaign.id!!.toString(),
                entries = if (due > BigDecimal.ZERO) mapOf(funderId to due) else emptyMap(),
                payouts = emptyMap(),
                winType = BalanceTxType.SPONSORSHIP_FEE,
                lossType = BalanceTxType.SPONSORSHIP_FEE,
            )
        }

        return campaignRepository.save(campaign.copy(status = status, settledAt = Date()))
    }

    private val isMoneyOn: Boolean get() = properties.enforce && moneyProperties.enforce

    private fun now(): Date = Date.from(clock.instant())

    /** The least [campaign]'s package lets it launch with, prize boosts plus missions; null for no floor. */
    private fun floorOf(campaign: SponsorCampaign): BigDecimal? = properties.packageOf(campaign.packageId)?.minBudget

    /**
     * Which of these events have settled — one query for the receipts, and
     * one read of the tournaments per [ROWS_PER_READ] events, not one per event.
     *
     * An event is settled when its receipt exists, not when its amounts look
     * finished. A boost that nobody won settles with paid and refunded both
     * zero, which is indistinguishable from an event that has not run yet, and
     * `SponsorSettlement` is the row that already answers this question for the
     * listener's idempotency guard.
     *
     * Or when it ended, completed or cancelled, with no sponsor money on it
     * (EG-605). Such an event never gets a receipt: the tournament publishes
     * none below a positive amount, and with brand money off every brand event
     * is one. Read off the receipts alone, a campaign holding one could never
     * close. Only the events without a receipt are asked about, through
     * [rows] when the caller has already read them, else through [rowsOf].
     */
    private fun settledIds(
        events: List<SponsorCampaignEvent>,
        rows: List<SponsorTournamentRow>? = null,
    ): Set<String> {
        if (events.isEmpty()) return emptySet()

        val receipts = settlementRepository.settledTournamentIds(events.map { it.tournamentId }).toSet()
        val waiting = events.map { it.tournamentId }.filterNot { receipts.contains(it) }.toSet()

        if (waiting.isEmpty()) return receipts

        val endedWithNoMoney = (rows ?: rowsOf(waiting))
            .filter { waiting.contains(it.id) && it.status.isTerminal && it.sponsorBoost.signum() == 0 }
            .map { it.id }

        return receipts + endedWithNoMoney
    }

    /**
     * [TournamentQueryService.rowsByIds] for any number of [ids]. It answers
     * at most [ROWS_PER_READ] ids at a time, and an event past that, left
     * unasked, would count as running for good: a campaign holding it could
     * neither complete nor be cancelled.
     */
    private fun rowsOf(ids: Collection<String>): List<SponsorTournamentRow> =
        ids.chunked(ROWS_PER_READ).flatMap { tournamentQueryService.rowsByIds(it) }

    /**
     * The events that keep a campaign from closing: the ones still running,
     * except those the brand added at no boost that have not started. A
     * cancel takes those out rather than waiting for them (EG-605); a
     * completion still waits, since they are going to run.
     */
    private fun holdingUp(
        events: List<SponsorCampaignEvent>,
        settled: Set<String>,
        rows: List<SponsorTournamentRow>,
    ): List<SponsorCampaignEvent> {
        val notStarted = rows.filter { it.status == TournamentStatus.SCHEDULED }.map { it.id }.toSet()

        return events.filter {
            !settled.contains(it.tournamentId) && !(it.boost.signum() == 0 && notStarted.contains(it.tournamentId))
        }
    }

    /** Locks [sponsorId]'s row until the transaction ends: see "One lock for every writer". */
    private fun lockBrand(sponsorId: Long) {
        val _ = sponsorRepository.findByIdForUpdate(sponsorId)
    }

    /**
     * Everything standing between this campaign and a launch, in the order the
     * brand should hear about it — the cheapest and most fundamental first, so
     * a draft with no budget is told that rather than that its billing member
     * is broke.
     *
     * [events] and [settled] are the campaign's events and which of them have
     * settled, when the caller has already read them (the detail does); left
     * out, they are read here, and only for a campaign without a term.
     */
    private fun launchBlockers(
        sponsor: Sponsor,
        campaign: SponsorCampaign,
        events: List<SponsorCampaignEvent>? = null,
        settled: Set<String>? = null,
    ): List<SponsorCampaignBlocker> = buildList {
        if (campaign.status != SponsorCampaignStatus.DRAFT) add(SponsorCampaignBlocker.NOT_DRAFT)
        if (!sponsor.canSpend) add(SponsorCampaignBlocker.BRAND_CANNOT_SPEND)
        val promised = campaign.prizeBoostBudget.add(campaign.missionBudget)

        if (promised <= BigDecimal.ZERO) add(SponsorCampaignBlocker.NO_BUDGET)
        if (promised > properties.maxCampaignBudget) add(SponsorCampaignBlocker.BUDGET_ABOVE_MAX)

        // The package's floor counts boosts and missions together, the same
        // sum the two checks above read.
        val floor = floorOf(campaign)

        if (floor != null && promised < floor) add(SponsorCampaignBlocker.BELOW_PACKAGE_MINIMUM)

        // Gate 2 (EG-602). Asked before the billing lookup, which ends the
        // list early when nobody is billed.
        if (gates.youthMoneyClash(campaign.id!!)) add(SponsorCampaignBlocker.YOUTH_MONEY_MISSION)

        // A campaign without a term closes once everything it holds has
        // settled, and the hourly sweep sees to one whose events ended with
        // no receipt: launched holding only events that have already run, it
        // would close within the hour (EG-605). The same "settled" the sweep
        // reads, so this and the close cannot disagree.
        if (properties.packageOf(campaign.packageId)?.periodDays == null) {
            val held = events ?: campaignEventRepository.findAllByCampaignId(campaign.id!!)

            if (held.isNotEmpty() && (settled ?: settledIds(held)).containsAll(held.map { it.tournamentId })) {
                add(SponsorCampaignBlocker.EVENTS_ALREADY_RUN)
            }
        }

        val billing = memberRepository.findBySponsorIdAndIsBillingTrue(sponsor.id!!)

        if (billing == null) {
            add(SponsorCampaignBlocker.NO_BILLING_MEMBER)

            return@buildList
        }

        val held = campaign.feeAmount.add(campaign.missionBudget)

        if (isMoneyOn && held > BigDecimal.ZERO && !moneyService.hasMoneyOnBalance(billing.user, held)) {
            add(SponsorCampaignBlocker.FEE_NOT_COVERED)
        }

        // Sponsor-authored copy has to have been read before money is held
        // against a mission that shows it.
        if (quizService.unreviewedIn(campaign.id!!).isNotEmpty()) {
            add(SponsorCampaignBlocker.QUIZ_NOT_REVIEWED)
        }
    }

    private fun closeBlockers(
        campaign: SponsorCampaign,
        unsettled: List<SponsorCampaignEvent>,
    ): List<SponsorCampaignBlocker> = buildList {
        if (campaign.status.isTerminal) add(SponsorCampaignBlocker.ALREADY_CLOSED)
        if (unsettled.isNotEmpty()) add(SponsorCampaignBlocker.EVENTS_STILL_RUNNING)
    }

    /**
     * The five compliance gates as the campaign's page reads them out
     * (EG-605), one per gate in gate order. Detail read only, like
     * [launchBlockers], and for its reason: gate 5 reads a balance.
     */
    private fun checks(
        sponsor: Sponsor,
        campaign: SponsorCampaign,
    ): List<SponsorCampaignCheck> = listOf(
        when (sponsor.category.policy) {
            SponsorCategoryPolicy.ALLOWED -> SponsorCampaignCheck.CATEGORY_ALLOWED
            SponsorCategoryPolicy.RESTRICTED -> SponsorCampaignCheck.CATEGORY_RESTRICTED
            SponsorCategoryPolicy.BLOCKED -> SponsorCampaignCheck.CATEGORY_BLOCKED
        },
        eventClassCheck(sponsor, campaign),
        SponsorCampaignCheck.INTEGRITY_OK,
        SponsorCampaignCheck.WINNERS_OPT_IN,
        moneyCheck(sponsor, campaign),
    )

    /**
     * Gate 2, asked of [SponsorGates], where its rule lives: nothing to say
     * unless the campaign holds a youth event, and then the category before
     * the money mission, the order the gate tells them in everywhere.
     */
    private fun eventClassCheck(
        sponsor: Sponsor,
        campaign: SponsorCampaign,
    ): SponsorCampaignCheck {
        val refusal = if (gates.holdsYouthEvent(campaign.id!!)) gates.youthRefusal(sponsor, campaign.id) else null

        return when (refusal) {
            null -> SponsorCampaignCheck.EVENT_CLASS_OK
            SponsorGateRefusal.YOUTH_CATEGORY -> SponsorCampaignCheck.YOUTH_CATEGORY
            SponsorGateRefusal.YOUTH_MONEY_MISSION -> SponsorCampaignCheck.YOUTH_MONEY_MISSION
        }
    }

    /**
     * Gate 5. With brand money off nothing is held whatever else is true, so
     * that is said first.
     *
     * A campaign that was launched had its money held then
     * ([SponsorCampaign.fundedAt] is set by the launch and by nothing else);
     * once it closes, that hold has been settled. One that never was — a
     * draft, or a draft cancelled before any launch — held nothing, and is
     * read by the draft rules: the billing member's balance, read once,
     * against what the launch will hold (the fee and the missions, the sum
     * the `FEE_NOT_COVERED` blocker weighs), and then against the prize
     * boosts too. Those are held per event as each one is created, not at
     * the launch, so falling short of them only warns.
     */
    private fun moneyCheck(
        sponsor: Sponsor,
        campaign: SponsorCampaign,
    ): SponsorCampaignCheck {
        if (!isMoneyOn) return SponsorCampaignCheck.MONEY_OFF
        if (campaign.fundedAt != null) return SponsorCampaignCheck.ESCROW_HELD

        val billing = memberRepository.findBySponsorIdAndIsBillingTrue(sponsor.id!!)
            ?: return SponsorCampaignCheck.NO_BILLING_MEMBER
        val balance = moneyService.findBalance(billing.user)?.availableAmount ?: BigDecimal.ZERO
        val held = campaign.feeAmount.add(campaign.missionBudget)

        return when {
            balance < held -> SponsorCampaignCheck.FEE_NOT_COVERED
            balance < held.add(campaign.prizeBoostBudget) -> SponsorCampaignCheck.BOOSTS_NOT_COVERED
            else -> SponsorCampaignCheck.ESCROW_COVERED
        }
    }

    /**
     * The refusal a blocker becomes when somebody asked anyway.
     *
     * The status codes are the ones these paths already returned; the wording
     * is the server's own and stays here rather than travelling on the wire,
     * because the client renders its blocker sentences from its translations.
     */
    private fun refuse(
        blocker: SponsorCampaignBlocker,
        sponsor: Sponsor,
        campaign: SponsorCampaign,
    ): ApiException = when (blocker) {
        SponsorCampaignBlocker.NOT_DRAFT ->
            ApiException(HttpStatus.CONFLICT, "This campaign has already been launched")

        SponsorCampaignBlocker.BRAND_CANNOT_SPEND ->
            ApiException(HttpStatus.CONFLICT, "${sponsor.name} cannot fund a campaign yet")

        SponsorCampaignBlocker.NO_BUDGET ->
            ApiException(HttpStatus.BAD_REQUEST, "A campaign needs a budget before it can be launched")

        SponsorCampaignBlocker.BUDGET_ABOVE_MAX ->
            ApiException(HttpStatus.BAD_REQUEST, "A campaign budget cannot exceed ${properties.maxCampaignBudget}")

        SponsorCampaignBlocker.BELOW_PACKAGE_MINIMUM ->
            ApiException(
                HttpStatus.BAD_REQUEST,
                "Prize boosts plus missions must come to at least ${floorOf(campaign)?.toPlainString()} on this package",
            )

        SponsorCampaignBlocker.YOUTH_MONEY_MISSION ->
            ApiException(
                HttpStatus.CONFLICT,
                "This campaign has a youth event and a money mission; remove one of them before launching",
            )

        SponsorCampaignBlocker.EVENTS_ALREADY_RUN ->
            ApiException(
                HttpStatus.CONFLICT,
                "Every event in this campaign has already run; add an upcoming one or take them out.",
            )

        SponsorCampaignBlocker.NO_BILLING_MEMBER ->
            ApiException(HttpStatus.CONFLICT, "Nobody is set to be billed for ${sponsor.name}")

        SponsorCampaignBlocker.FEE_NOT_COVERED ->
            ApiException(HttpStatus.BAD_REQUEST, "${sponsor.name} cannot cover the campaign fee")

        SponsorCampaignBlocker.ALREADY_CLOSED ->
            ApiException(HttpStatus.CONFLICT, "This campaign is already closed")

        SponsorCampaignBlocker.EVENTS_STILL_RUNNING ->
            ApiException(
                HttpStatus.CONFLICT,
                "This campaign still has events running; it can be closed once they settle",
            )

        SponsorCampaignBlocker.QUIZ_NOT_REVIEWED ->
            ApiException(
                HttpStatus.CONFLICT,
                "A mission here carries a quiz nobody has approved yet",
            )
    }

    /**
     * A campaign of another brand is a 404, not a 403. The id space must not
     * become an oracle for which brands are running what.
     */
    private fun require(sponsorId: Long, campaignId: Long): SponsorCampaign {
        val campaign = campaignRepository.findById(campaignId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")

        if (campaign.sponsor.id != sponsorId) {
            throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")
        }

        return campaign
    }

    private fun normalize(amount: BigDecimal): BigDecimal =
        amount.max(BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP)

    private fun toDto(
        campaign: SponsorCampaign,
        events: List<SponsorCampaignEvent> = emptyList(),
        settled: Set<String> = emptySet(),
        rows: Map<String, SponsorTournamentRowDto> = emptyMap(),
        launchBlockers: List<SponsorCampaignBlocker> = emptyList(),
        closeBlockers: List<SponsorCampaignBlocker> = emptyList(),
        blockingTournamentIds: List<String> = emptyList(),
        checks: List<SponsorCampaignCheck> = emptyList(),
    ): SponsorCampaignDto = SponsorCampaignDto(
        id = campaign.id!!,
        name = campaign.name,
        status = campaign.status.name,
        prizeBoostBudget = campaign.prizeBoostBudget,
        missionBudget = campaign.missionBudget,
        committedMissions = campaign.committedMissions,
        committedBoost = campaign.committedBoost,
        spentBoost = campaign.spentBoost,
        refundedBoost = campaign.refundedBoost,
        remainingBudget = campaign.prizeBoostBudget.subtract(campaign.committedBoost).max(BigDecimal.ZERO),
        feeAmount = campaign.feeAmount,
        editable = campaign.status.isEditable,
        fundedAt = campaign.fundedAt?.time,
        settledAt = campaign.settledAt?.time,
        events = events.map {
            SponsorCampaignEventDto(
                tournamentId = it.tournamentId,
                boost = it.boost,
                paidAmount = it.paidAmount,
                refundedAmount = it.refundedAmount,
                settled = settled.contains(it.tournamentId),
                tournament = rows[it.tournamentId],
            )
        },
        launchBlockers = launchBlockers.map { it.name },
        closeBlockers = closeBlockers.map { it.name },
        blockingTournamentIds = blockingTournamentIds,
        packageId = campaign.packageId,
        endsAt = campaign.endsAt?.time,
        takesEvents = campaign.takesEvents(now()),
        checks = checks.map { CampaignCheckDto(gate = it.gate, status = it.status.name, code = it.name) },
    )

    private fun audit(sponsorId: Long, actorUserId: Long?, action: String, detail: String? = null) {
        auditRepository.save(
            SponsorAuditEvent(
                sponsorId = sponsorId,
                actorUserId = actorUserId,
                action = action,
                detail = detail,
            ),
        )
    }

    private companion object {
        /** The most ids `TournamentQueryService.rowsByIds` answers in one call. */
        const val ROWS_PER_READ = 200
    }
}
