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
     * Re-granting after a withdrawal writes a fresh timestamp on the same row
     * rather than a second one: the unique constraint says one person agrees to
     * one thing for one brand once, and a history of toggles is not evidence of
     * anything except indecision.
     */
    @Transactional
    fun grant(userId: Long, missionId: Long, evidence: String?): SponsorConsentDto {
        val mission = requireOpenMission(missionId, userId)
        val sponsor = mission.campaign.sponsor
        val purpose = SponsorConsentPurpose.NEWSLETTER
        val existing = consentRepository.findByUserIdAndSponsorIdAndPurpose(userId, sponsor.id!!, purpose)

        val saved = consentRepository.save(
            SponsorConsent(
                id = existing?.id,
                userId = userId,
                sponsorId = sponsor.id!!,
                campaignId = mission.campaign.id,
                missionId = missionId,
                purpose = purpose,
                shares = purpose.shares,
                // Snapshotted, not referenced.
                text = textFor(sponsor.name, purpose),
                textVersion = properties.consentTextVersion,
                grantedAt = Date(),
                withdrawnAt = null,
                evidence = evidence?.take(200),
            ),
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

    /** What a prize winner of [tournamentId] may let its brand do with their name (EG-604). Not yet offered. */
    @Suppress("UNUSED_PARAMETER")
    fun mediaOffers(userId: Long, tournamentId: String): List<MediaConsentOfferDto> = emptyList()

    /** A prize winner agreeing to be named by a campaign's brand (EG-604). Not yet taken. */
    @Suppress("UNUSED_PARAMETER")
    @Transactional
    fun grantMedia(userId: Long, campaignId: Long, purpose: String, evidence: String?): SponsorConsentDto =
        throw ApiException(HttpStatus.NOT_FOUND, "No prize place in this campaign")

    /** Everything this player has ever agreed to, withdrawn or not. */
    fun mine(userId: Long): List<SponsorConsentDto> = consentRepository
        .findAllByUserIdOrderByGrantedAtDescIdDesc(userId)
        .map { toDto(it, sponsorRepository.findById(it.sponsorId).orElse(null)) }

    /**
     * The list a brand may actually act on.
     *
     * Withdrawn rows are absent rather than marked: a brand exporting this must
     * not be able to read a withdrawal as a soft no.
     */
    fun forBrand(slug: String, userId: Long): List<SponsorConsentDto> {
        val access = guard.require(slug, userId, SponsorCapability.VIEW)

        return consentRepository
            .findAllBySponsorIdAndWithdrawnAtIsNull(access.sponsor.id!!)
            .map { toDto(it, access.sponsor) }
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
     * The sentence a player agrees to.
     *
     * Assembled from the purpose so it can never promise less than the record
     * says leaves. It names the brand, the fields, the fact that this is a paid
     * mission, and that withdrawing costs nothing.
     */
    private fun textFor(sponsorName: String, purpose: SponsorConsentPurpose): String = when (purpose) {
        SponsorConsentPurpose.NEWSLETTER ->
            "You agree that PlayChess2Earn may give $sponsorName your ${purpose.shares.replace(",", " and ")} " +
                "so it can e-mail you about its own products. This is a paid mission: the reward is yours to " +
                "keep, and withdrawing later does not take it back. You can withdraw at any time from your " +
                "consents, and $sponsorName is told when you do."
    }

    private fun toDto(consent: SponsorConsent, sponsor: Sponsor?): SponsorConsentDto = SponsorConsentDto(
        id = consent.id!!,
        sponsorSlug = sponsor?.slug,
        sponsorName = sponsor?.name,
        purpose = consent.purpose.name,
        shares = consent.shares,
        text = consent.text,
        textVersion = consent.textVersion,
        grantedAt = consent.grantedAt.time,
        withdrawnAt = consent.withdrawnAt?.time,
    )
}
