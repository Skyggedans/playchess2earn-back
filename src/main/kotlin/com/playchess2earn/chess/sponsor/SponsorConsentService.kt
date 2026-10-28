package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.ConsentOfferDto
import com.playchess2earn.chess.sponsor.dto.MediaConsentOfferDto
import com.playchess2earn.chess.sponsor.dto.SponsorConsentDto
import com.playchess2earn.chess.tournament.TournamentQueryService
import com.playchess2earn.chess.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * Granting, listing and withdrawing consent for a brand to contact somebody.
 *
 * ### The one thing this service is careful about
 *
 * Every other mission asks a player to do something. This one asks them to
 * *agree* to something, and pays them for it, and what they agree to leaves the
 * platform. So:
 *
 *  - the wording is written onto the record, not referenced, so a brand editing
 *    its blurb cannot change what people already agreed to;
 *  - what is shared is an enumerated list of fields, because "marketing" is not
 *    something anybody can knowingly consent to;
 *  - withdrawal sets a column and keeps the row, because deleting it would
 *    destroy the evidence that consent was ever given;
 *  - the reward already paid stays paid, and the copy says so — a withdrawal
 *    that cost money would make the original consent something other than
 *    freely given.
 *
 * ### What it is not
 *
 * It is not a legal opinion. Whether consent bought with a reward is freely
 * given under the GDPR is a question for a lawyer, and until somebody answers
 * it `SponsorProperties.consentMissionsEnabled` stays false and no brand can
 * buy the mission at all.
 *
 * ### Media consents (EG-604)
 *
 * The other kind asks a prize winner of a brand's settled event whether the
 * brand may put them on a winner badge or name them in its own posts. Nothing
 * is paid, there is no mission and no signal, and so the switch above does
 * not hold it back. It is asked only of somebody whose place paid, on an
 * event one of the brand's campaigns holds — boosted or attached at no boost.
 * Like the newsletter it is per brand: one row per person, brand and purpose,
 * which a re-grant through any of the brand's campaigns rewrites.
 */
@Service
@Transactional(readOnly = true)
class SponsorConsentService(
    private val consentRepository: SponsorConsentRepository,
    private val missionRepository: SponsorMissionRepository,
    private val sponsorRepository: SponsorRepository,
    private val missionService: MissionService,
    private val resolver: MissionCandidateResolver,
    private val guard: SponsorGuard,
    private val properties: SponsorProperties,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val tournamentQueryService: TournamentQueryService,
    private val userRepository: UserRepository,
) {
    /**
     * What a player is being asked to agree to, before they agree to it.
     *
     * The wording is assembled here rather than stored on the mission because
     * the fields it names come from the purpose, and a brand must not be able
     * to write a sentence that promises less than the record says it shares.
     */
    fun offer(userId: Long, missionId: Long): ConsentOfferDto {
        val mission = requireOpenMission(missionId, userId)
        val sponsor = mission.campaign.sponsor
        val purpose = SponsorConsentPurpose.NEWSLETTER

        return ConsentOfferDto(
            missionId = missionId,
            sponsorName = sponsor.name,
            purpose = purpose.name,
            shares = purpose.shares,
            text = textFor(sponsor.name, purpose),
            textVersion = properties.consentTextVersion,
            granted = consentRepository
                .findByUserIdAndSponsorIdAndPurpose(userId, sponsor.id!!, purpose)
                ?.isActive == true,
        )
    }

    /**
     * Records the agreement, verbatim, and tells the mission.
     *
     * A re-grant rewrites the same row; [upsert] says why.
     */
    @Transactional
    fun grant(userId: Long, missionId: Long, evidence: String?): SponsorConsentDto {
        val mission = requireOpenMission(missionId, userId)
        val sponsor = mission.campaign.sponsor

        val saved = upsert(
            userId = userId,
            sponsor = sponsor,
            campaignId = mission.campaign.id,
            missionId = missionId,
            purpose = SponsorConsentPurpose.NEWSLETTER,
            textVersion = properties.consentTextVersion,
            evidence = evidence,
        )

        missionService.record(
            MissionSignal(
                kind = MissionSignalKind.CONSENT_GRANTED,
                userId = userId,
                value = 1,
                occurredAt = saved.grantedAt.toInstant(),
            ),
        )

        return toDto(saved, sponsor)
    }

    /**
     * Takes it back.
     *
     * One click, recorded, and the row stays. What was already paid stays paid
     * — that is the mitigation for paying for consent at all, and it is stated
     * in the copy the player agreed to.
     */
    @Transactional
    fun withdraw(userId: Long, consentId: Long): SponsorConsentDto {
        val consent = consentRepository.findById(consentId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such consent")

        if (consent.userId != userId) throw ApiException(HttpStatus.NOT_FOUND, "No such consent")

        val saved = if (consent.isActive) {
            consentRepository.save(consent.copy(withdrawnAt = Date()))
        } else {
            consent
        }

        return toDto(saved, sponsorRepository.findById(saved.sponsorId).orElse(null))
    }

    /**
     * What a prize winner of [tournamentId] may let its brand do with their
     * name (EG-604): a winner badge, then a name in media.
     *
     * Empty unless one of a campaign's events is [tournamentId] and the caller
     * holds a paid place on it now that it has settled. Each offer says
     * whether the caller's consent for it stands, which, being per brand, it
     * may already do from another of the brand's events.
     */
    fun mediaOffers(userId: Long, tournamentId: String): List<MediaConsentOfferDto> {
        val event = campaignEventRepository.findByTournamentId(tournamentId) ?: return emptyList()
        val prize = tournamentQueryService.prizePlaceOf(tournamentId, userId) ?: return emptyList()
        val campaign = event.campaign
        val sponsor = campaign.sponsor

        // Owner decision, 2026-10-28 (EG-629): a brand that may no longer
        // spend, or a campaign that was cancelled, asks nobody. The grant is
        // refused at the gate anyway, so the form was a question asked for
        // nothing. A COMPLETED campaign still asks: its events happened, the
        // brand is named on them, and that is the ordinary state of an event
        // whose prizes have just been paid.
        if (!sponsor.status.canSpend || campaign.status == SponsorCampaignStatus.CANCELLED) {
            return emptyList()
        }

        return MEDIA_PURPOSES.map { purpose ->
            val standing = consentRepository
                .findByUserIdAndSponsorIdAndPurpose(userId, sponsor.id!!, purpose)
                ?.takeIf { it.isActive }

            MediaConsentOfferDto(
                campaignId = campaign.id!!,
                sponsorSlug = sponsor.slug,
                sponsorName = sponsor.name,
                tournamentId = tournamentId,
                place = prize.place,
                purpose = purpose.name,
                shares = purpose.shares,
                text = textFor(sponsor.name, purpose),
                textVersion = properties.mediaConsentTextVersion,
                granted = standing != null,
                consentId = standing?.id,
                grantedAt = standing?.grantedAt?.time,
            )
        }
    }

    /**
     * A prize winner agreeing to be named by the brand behind [campaignId]
     * (EG-604).
     *
     * A 400 for any purpose but the two media ones: the newsletter is the paid
     * mission's, behind its own switch. A 404 unless the caller holds a paid
     * place on a settled event of that campaign, which is also the answer for
     * a campaign that does not exist. Then the brand's one row for the purpose
     * is written the way [grant] writes it, through this campaign. No mission
     * and no signal: nothing anywhere counts this as earned.
     */
    @Transactional
    fun grantMedia(userId: Long, campaignId: Long, purpose: String, evidence: String?): SponsorConsentDto {
        val media = MEDIA_PURPOSES.firstOrNull { it.name == purpose }
            ?: throw ApiException(HttpStatus.BAD_REQUEST, "Only WINNER_BADGE or NAME_IN_MEDIA can be agreed to here")

        // The first paid place is enough; a campaign holds the brand's own
        // short list of events, asked one at a time until one answers.
        val event = campaignEventRepository
            .findAllByCampaignId(campaignId)
            .firstOrNull { tournamentQueryService.prizePlaceOf(it.tournamentId, userId) != null }
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No prize place in this campaign")
        val sponsor = event.campaign.sponsor

        val saved = upsert(
            userId = userId,
            sponsor = sponsor,
            campaignId = event.campaign.id,
            missionId = null,
            purpose = media,
            textVersion = properties.mediaConsentTextVersion,
            evidence = evidence,
        )

        return toDto(saved, sponsor)
    }

    /** Everything this player has ever agreed to, withdrawn or not. */
    fun mine(userId: Long): List<SponsorConsentDto> = consentRepository
        .findAllByUserIdOrderByGrantedAtDescIdDesc(userId)
        .map { toDto(it, sponsorRepository.findById(it.sponsorId).orElse(null)) }

    /**
     * The list a brand may actually act on.
     *
     * Withdrawn rows are absent rather than marked: a brand exporting this must
     * not be able to read a withdrawal as a soft no.
     *
     * Each row names the person (EG-604): a brand that may put a winner on a
     * badge has to know whom. The nicknames are read in one query.
     */
    fun forBrand(slug: String, userId: Long): List<SponsorConsentDto> {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)
        val consents = consentRepository.findAllBySponsorIdAndWithdrawnAtIsNull(access.sponsor.id!!)
        val nicknames = userRepository
            .findAllById(consents.map { it.userId }.distinct())
            .associate { it.id to it.nickname }

        return consents.map { toDto(it, access.sponsor, nickname = nicknames[it.userId]) }
    }

    private fun requireOpenMission(missionId: Long, userId: Long): SponsorMission {
        if (!properties.consentMissionsEnabled) {
            throw ApiException(HttpStatus.NOT_FOUND, "No such mission")
        }

        val mission = missionRepository.findById(missionId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        if (mission.template != MissionTemplate.NEWSLETTER_OPT_IN || !mission.status.isOpen) {
            throw ApiException(HttpStatus.NOT_FOUND, "No such mission")
        }

        val candidate = resolver.resolve(userId, mission.tournamentId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        // 404 rather than 403, like every other mission read: a farm account
        // must not learn that a mission it cannot earn from exists.
        if (!MissionEligibility.evaluate(mission, candidate, java.time.Instant.now()).isEligible) {
            throw ApiException(HttpStatus.NOT_FOUND, "No such mission")
        }

        return mission
    }

    /**
     * Writes the one row a person has for [purpose] with this brand.
     *
     * Re-granting after a withdrawal, or over a consent that stands, writes a
     * fresh timestamp and the campaign it came through on the same row rather
     * than a second one: the unique constraint says one person agrees to one
     * thing for one brand once, and a history of toggles is not evidence of
     * anything except indecision.
     */
    private fun upsert(
        userId: Long,
        sponsor: Sponsor,
        campaignId: Long?,
        missionId: Long?,
        purpose: SponsorConsentPurpose,
        textVersion: String,
        evidence: String?,
    ): SponsorConsent {
        val existing = consentRepository.findByUserIdAndSponsorIdAndPurpose(userId, sponsor.id!!, purpose)

        return consentRepository.save(
            SponsorConsent(
                id = existing?.id,
                userId = userId,
                sponsorId = sponsor.id!!,
                campaignId = campaignId,
                missionId = missionId,
                purpose = purpose,
                shares = purpose.shares,
                // Snapshotted, not referenced.
                text = textFor(sponsor.name, purpose),
                textVersion = textVersion,
                grantedAt = Date(),
                withdrawnAt = null,
                evidence = evidence?.take(200),
            ),
        )
    }

    /**
     * The sentence a player agrees to.
     *
     * Assembled from the purpose so it can never promise less than the record
     * says leaves. It names the brand, the fields, whether it is paid — the
     * newsletter is a paid mission, the media consents are paid for by nobody —
     * and that withdrawing costs nothing. The media ones say "events it
     * sponsors" because they are per brand, not per campaign.
     *
     * What a withdrawal does is said as it is (EG-604): the person leaves the
     * brand's list ([forBrand]) at once. Nothing notifies the brand, so no
     * sentence says it is told. A change of wording bumps its version; rows
     * already stored keep the sentence they were given.
     */
    private fun textFor(sponsorName: String, purpose: SponsorConsentPurpose): String = when (purpose) {
        SponsorConsentPurpose.NEWSLETTER ->
            "You agree that PlayChess2Earn may give $sponsorName your ${purpose.shares.replace(",", " and ")} " +
                "so it can e-mail you about its own products. This is a paid mission: the reward is yours to " +
                "keep, and withdrawing later does not take it back. You can withdraw at any time from your " +
                "consents, and you drop off $sponsorName's list of who agreed at once."

        SponsorConsentPurpose.WINNER_BADGE ->
            "You agree that $sponsorName may show your nickname, avatar and placing on a winner badge for events " +
                "it sponsors on PlayChess2Earn. Nothing is paid for this. You can withdraw at any time from your " +
                "consents, and you drop off $sponsorName's list of who agreed at once."

        SponsorConsentPurpose.NAME_IN_MEDIA ->
            "You agree that $sponsorName may name you, with your nickname and placing, in its own posts and press " +
                "about events it sponsors on PlayChess2Earn. Nothing is paid for this. You can withdraw at any " +
                "time from your consents, and you drop off $sponsorName's list of who agreed at once."
    }

    private fun toDto(
        consent: SponsorConsent,
        sponsor: Sponsor?,
        nickname: String? = null,
    ): SponsorConsentDto = SponsorConsentDto(
        id = consent.id!!,
        sponsorSlug = sponsor?.slug,
        sponsorName = sponsor?.name,
        purpose = consent.purpose.name,
        shares = consent.shares,
        text = consent.text,
        textVersion = consent.textVersion,
        grantedAt = consent.grantedAt.time,
        withdrawnAt = consent.withdrawnAt?.time,
        nickname = nickname,
        campaignId = consent.campaignId,
    )

    private companion object {
        /** The media consents, in the order a prize winner is asked for them. */
        val MEDIA_PURPOSES = listOf(SponsorConsentPurpose.WINNER_BADGE, SponsorConsentPurpose.NAME_IN_MEDIA)
    }
}
