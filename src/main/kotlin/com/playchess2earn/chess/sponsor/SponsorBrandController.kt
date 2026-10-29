package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.web.ResponseHeaders
import com.playchess2earn.chess.sponsor.dto.BrandDto
import com.playchess2earn.chess.sponsor.dto.BrandSummaryDto
import com.playchess2earn.chess.sponsor.dto.SponsorAvailableEventDto
import com.playchess2earn.chess.sponsor.dto.SponsorBudgetDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignEventsAttachDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignUpdateDto
import com.playchess2earn.chess.sponsor.dto.SponsorConsentDto
import com.playchess2earn.chess.sponsor.dto.SponsorCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorDashboardDto
import com.playchess2earn.chess.sponsor.dto.SponsorMemberAddDto
import com.playchess2earn.chess.sponsor.dto.SponsorMemberRoleDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionTemplateDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizDto
import com.playchess2earn.chess.sponsor.dto.SponsorQuizSaveDto
import com.playchess2earn.chess.sponsor.dto.SponsorStatementPageDto
import com.playchess2earn.chess.sponsor.dto.SponsorUpdateDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.nio.charset.StandardCharsets

/**
 * The private side of a brand: registering one, editing it, staffing it.
 *
 * Under `/brands`, so everything here falls to the authenticated catch-all in
 * `WebSecurityConfig` and needs no entry of its own. The split from the public
 * `/sponsors` namespace is deliberate and load-bearing: it makes `_requiresAuth`
 * on the client one clause, `robots.txt` one `Disallow`, and mirrors the
 * `/@nickname` versus `/@me` split the app already uses.
 *
 * Authorization is not done here. Every method hands the caller's id to
 * [SponsorService], which goes through [SponsorGuard] — one chokepoint rather
 * than a role check per endpoint.
 */
@RestController
@RequestMapping("/brands")
class SponsorBrandController(
    private val sponsorService: SponsorService,
    private val sponsorQueryService: SponsorQueryService,
    private val sponsorCampaignService: SponsorCampaignService,
    private val campaignEventService: SponsorCampaignEventService,
    private val missionService: MissionService,
    private val missionCatalog: MissionCatalog,
    private val quizService: SponsorQuizService,
    private val consentService: SponsorConsentService,
    private val sponsorLogoService: SponsorLogoService,
    private val statementService: SponsorStatementService,
    private val userService: UserService,
) {
    @GetMapping
    fun myBrands(authentication: Authentication): List<BrandSummaryDto> =
        sponsorService.myBrands(authentication.userId())

    @PostMapping
    fun register(
        authentication: Authentication,
        @Valid @RequestBody dto: SponsorCreateDto,
    ): BrandDto = sponsorService.register(authentication.userId(), dto)

    @GetMapping("/{slug}")
    fun brand(authentication: Authentication, @PathVariable slug: String): BrandDto =
        sponsorService.brand(slug, authentication.userId())

    @PutMapping("/{slug}")
    fun update(
        authentication: Authentication,
        @PathVariable slug: String,
        @Valid @RequestBody dto: SponsorUpdateDto,
    ): BrandDto = sponsorService.update(slug, authentication.userId(), dto)

    /**
     * The brand kit's logo.
     *
     * `@RequestParam` rather than `@RequestBody`, matching the avatar endpoint —
     * this is multipart, not JSON. Every guard is in [SponsorLogoService] and
     * runs before a byte reaches the bucket.
     */
    @PostMapping("/{slug}/logo")
    fun uploadLogo(
        authentication: Authentication,
        @PathVariable slug: String,
        @RequestParam file: MultipartFile,
    ): BrandDto {
        sponsorLogoService.upload(slug, authentication.userId(), file)

        return sponsorService.brand(slug, authentication.userId())
    }

    @GetMapping("/{slug}/dashboard")
    fun dashboard(authentication: Authentication, @PathVariable slug: String): SponsorDashboardDto =
        sponsorQueryService.dashboard(slug, authentication.userId())

    @GetMapping("/{slug}/budget")
    fun budget(authentication: Authentication, @PathVariable slug: String): SponsorBudgetDto =
        sponsorQueryService.budget(slug, authentication.userId())

    /**
     * The brand's money from the ledger, newest first: the whole brand, or one
     * campaign and its events (EG-610).
     *
     * Paged by cursor: `after` is the `nextCursor` the previous page carried,
     * and is left off for the first one (EG-633).
     */
    @GetMapping("/{slug}/statement")
    fun statement(
        authentication: Authentication,
        @PathVariable slug: String,
        @RequestParam(required = false) campaignId: Long?,
        @RequestParam(required = false) after: String?,
        @RequestParam(defaultValue = "50") size: Int,
    ): SponsorStatementPageDto = statementService.statement(slug, authentication.userId(), campaignId, after, size)

    /**
     * The same statement as a CSV download.
     *
     * The content type is set on the response rather than declared with
     * `produces`: the client fetches this with its shared headers, which ask
     * for JSON, and a `produces = text/csv` mapping would refuse that request
     * with a 406 before it ever reached here.
     */
    @GetMapping("/{slug}/statement.csv")
    fun statementCsv(
        authentication: Authentication,
        @PathVariable slug: String,
        @RequestParam(required = false) campaignId: Long?,
    ): ResponseEntity<String> {
        val export = statementService.export(slug, authentication.userId(), campaignId)

        return ResponseEntity
            .ok()
            .contentType(MediaType("text", "csv", StandardCharsets.UTF_8))
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"${SponsorStatementCsv.filename(slug, campaignId)}\"",
            ).header(ResponseHeaders.STATEMENT_TRUNCATED, (export.truncatedAt != null).toString())
            .body(SponsorStatementCsv.render(export.rows, export.truncatedAt))
    }

    @PostMapping("/{slug}/submit")
    fun submit(authentication: Authentication, @PathVariable slug: String): BrandDto =
        sponsorService.submitForReview(slug, authentication.userId())

    @PostMapping("/{slug}/close")
    fun close(authentication: Authentication, @PathVariable slug: String): BrandDto =
        sponsorService.close(slug, authentication.userId())

    @GetMapping("/{slug}/campaigns")
    fun campaigns(authentication: Authentication, @PathVariable slug: String): List<SponsorCampaignDto> =
        sponsorCampaignService.list(slug, authentication.userId())

    @PostMapping("/{slug}/campaigns")
    fun createCampaign(
        authentication: Authentication,
        @PathVariable slug: String,
        @Valid @RequestBody dto: SponsorCampaignCreateDto,
    ): SponsorCampaignDto = sponsorCampaignService.create(slug, authentication.userId(), dto)

    @GetMapping("/{slug}/campaigns/{campaignId}")
    fun campaign(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
    ): SponsorCampaignDto = sponsorCampaignService.get(slug, authentication.userId(), campaignId)

    @PutMapping("/{slug}/campaigns/{campaignId}")
    fun updateCampaign(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
        @Valid @RequestBody dto: SponsorCampaignUpdateDto,
    ): SponsorCampaignDto = sponsorCampaignService.update(slug, authentication.userId(), campaignId, dto)

    @PostMapping("/{slug}/campaigns/{campaignId}/launch")
    fun launchCampaign(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
    ): SponsorCampaignDto = sponsorCampaignService.launch(slug, authentication.userId(), campaignId)

    @PostMapping("/{slug}/campaigns/{campaignId}/cancel")
    fun cancelCampaign(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
    ): SponsorCampaignDto = sponsorCampaignService.cancel(slug, authentication.userId(), campaignId)

    /** The brand's upcoming events in no campaign yet, and why [campaignId] cannot take one (EG-605). */
    @GetMapping("/{slug}/events/available")
    fun availableEvents(
        authentication: Authentication,
        @PathVariable slug: String,
        @RequestParam campaignId: Long,
    ): List<SponsorAvailableEventDto> = campaignEventService.available(slug, authentication.userId(), campaignId)

    @PostMapping("/{slug}/campaigns/{campaignId}/events")
    fun attachEvents(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
        @Valid @RequestBody dto: SponsorCampaignEventsAttachDto,
    ): SponsorCampaignDto = campaignEventService.attach(slug, authentication.userId(), campaignId, dto.tournamentIds)

    @DeleteMapping("/{slug}/campaigns/{campaignId}/events/{tournamentId}")
    fun detachEvent(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
        @PathVariable tournamentId: String,
    ): SponsorCampaignDto = campaignEventService.detach(slug, authentication.userId(), campaignId, tournamentId)

    @GetMapping("/mission-templates")
    fun missionTemplates(): List<SponsorMissionTemplateDto> = missionCatalog.templates()

    @GetMapping("/{slug}/campaigns/{campaignId}/missions")
    fun missions(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
    ): List<SponsorMissionDto> = missionService.list(slug, authentication.userId(), campaignId)

    @PostMapping("/{slug}/campaigns/{campaignId}/missions")
    fun createMission(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
        @Valid @RequestBody dto: SponsorMissionCreateDto,
    ): SponsorMissionDto = missionService.create(slug, authentication.userId(), campaignId, dto)

    @DeleteMapping("/{slug}/campaigns/{campaignId}/missions/{missionId}")
    fun deleteMission(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable campaignId: Long,
        @PathVariable missionId: Long,
    ) = missionService.delete(slug, authentication.userId(), campaignId, missionId)

    @GetMapping("/{slug}/missions/{missionId}/quiz")
    fun quiz(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable missionId: Long,
    ): SponsorQuizDto = quizService.forBrand(slug, authentication.userId(), missionId)

    @PutMapping("/{slug}/missions/{missionId}/quiz")
    fun saveQuiz(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable missionId: Long,
        @Valid @RequestBody dto: SponsorQuizSaveDto,
    ): SponsorQuizDto = quizService.save(slug, authentication.userId(), missionId, dto)

    @PostMapping("/{slug}/missions/{missionId}/quiz/submit")
    fun submitQuiz(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable missionId: Long,
    ): SponsorQuizDto = quizService.submitForReview(slug, authentication.userId(), missionId)

    /**
     * Who agreed to hear from this brand.
     *
     * Withdrawn rows are absent rather than marked: a brand exporting this must
     * not be able to read somebody's withdrawal as a soft no.
     */
    @GetMapping("/{slug}/consents")
    fun consents(authentication: Authentication, @PathVariable slug: String): List<SponsorConsentDto> =
        consentService.forBrand(slug, authentication.userId())

    @PostMapping("/{slug}/members")
    fun addMember(
        authentication: Authentication,
        @PathVariable slug: String,
        @Valid @RequestBody dto: SponsorMemberAddDto,
    ): BrandDto = sponsorService.addMember(slug, authentication.userId(), dto)

    @PutMapping("/{slug}/members/{userId}")
    fun changeRole(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable userId: Long,
        @Valid @RequestBody dto: SponsorMemberRoleDto,
    ): BrandDto = sponsorService.changeRole(slug, authentication.userId(), userId, dto.role)

    @DeleteMapping("/{slug}/members/{userId}")
    fun removeMember(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable userId: Long,
    ): BrandDto = sponsorService.removeMember(slug, authentication.userId(), userId)

    @PostMapping("/{slug}/members/{userId}/billing")
    fun setBilling(
        authentication: Authentication,
        @PathVariable slug: String,
        @PathVariable userId: Long,
    ): BrandDto = sponsorService.setBilling(slug, authentication.userId(), userId)

    private fun Authentication.userId(): Long =
        userService.getAuthenticatedUser(this).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
