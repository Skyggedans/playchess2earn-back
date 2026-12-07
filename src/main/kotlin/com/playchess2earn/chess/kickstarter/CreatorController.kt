package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.AdminFunnelRowDto
import com.playchess2earn.chess.kickstarter.dto.AdminInfluencerDto
import com.playchess2earn.chess.kickstarter.dto.CreatorApplicationDto
import com.playchess2earn.chess.kickstarter.dto.CreatorDashboardDto
import com.playchess2earn.chess.kickstarter.dto.CreatorPoolDto
import com.playchess2earn.chess.kickstarter.dto.CreatorPublicationDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterPayoutDto
import com.playchess2earn.chess.kickstarter.dto.NewPublicationDto
import com.playchess2earn.chess.kickstarter.dto.PayoutUpdateDto
import com.playchess2earn.chess.kickstarter.dto.TagResultDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.user.UserService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** The creator program's public and creator-facing endpoints (EG-875). */
@RestController
class CreatorController(
    private val program: CreatorProgramService,
    private val userService: UserService,
) {
    /** Always 204: the answer must not say whether an address has applied. */
    @PostMapping("/kickstarter/creators")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun apply(
        @Valid @RequestBody body: CreatorApplicationDto,
        request: HttpServletRequest,
    ) = program.apply(body, ClientIpUtil.resolve(request))

    @PostMapping("/kickstarter/creators/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun confirm(
        @Valid @RequestBody body: ConfirmSubscriptionRequest,
    ) {
        if (!program.confirm(body.token)) throw ApiException(HttpStatus.NOT_FOUND, "This confirmation link is not valid")
    }

    @GetMapping("/kickstarter/creators/me")
    fun dashboard(authentication: Authentication): CreatorDashboardDto = program.dashboard(confirmedEmail(authentication))

    @PostMapping("/kickstarter/creators/me/publications")
    fun addPublication(
        authentication: Authentication,
        @Valid @RequestBody body: NewPublicationDto,
    ): CreatorPublicationDto = program.addPublication(confirmedEmail(authentication), body)

    /**
     * The account's email, once the account has confirmed it — so signing up
     * with somebody else's address cannot open their creator dashboard.
     */
    private fun confirmedEmail(authentication: Authentication): String {
        val user = userService.getAuthenticatedUser(authentication)

        if (user.emailConfirmedAt == null) throw ApiException(HttpStatus.FORBIDDEN, "Confirm your account's email first")

        return user.email
    }
}

/** The creator program's admin side (EG-875). ADMIN only, by the security config. */
@RestController
class CreatorAdminController(
    private val admin: CreatorAdminService,
) {
    @GetMapping("/admin/kickstarter/creators")
    fun list(
        @RequestParam(required = false) status: InfluencerStatus?,
        @RequestParam(required = false) q: String?,
    ): List<AdminInfluencerDto> = admin.list(status, q)

    @PostMapping("/admin/kickstarter/creators/{id}/approve")
    fun approve(
        @PathVariable id: Long,
    ): AdminInfluencerDto = admin.approve(id)

    @PostMapping("/admin/kickstarter/creators/{id}/reject")
    fun reject(
        @PathVariable id: Long,
    ): AdminInfluencerDto = admin.reject(id)

    @PutMapping("/admin/kickstarter/publications/{id}/verified")
    fun verify(
        @PathVariable id: Long,
        @RequestParam verified: Boolean,
    ): CreatorPublicationDto = admin.verifyPublication(id, verified)

    @GetMapping("/admin/kickstarter/tags.csv")
    fun tagsCsv(): ResponseEntity<String> = csvFile("kickstarter-ref-tags.csv", admin.tagsCsv())

    @GetMapping("/admin/kickstarter/results")
    fun results(): List<TagResultDto> = admin.results()

    @PutMapping("/admin/kickstarter/results")
    fun upsertResult(
        @Valid @RequestBody body: TagResultDto,
    ): TagResultDto = admin.upsertResult(body)

    /** The CSV as text: the admin pastes or uploads Kickstarter's referral export. */
    @PostMapping("/admin/kickstarter/results/import", consumes = ["text/csv", "text/plain"])
    fun importResults(
        @RequestBody csv: String,
    ): List<TagResultDto> = admin.importResults(csv)

    @GetMapping("/admin/kickstarter/creator-funnel")
    fun funnel(): List<AdminFunnelRowDto> = admin.funnel()

    @GetMapping("/admin/kickstarter/pool")
    fun pool(): CreatorPoolDto = admin.pool()

    @GetMapping("/admin/kickstarter/payouts")
    fun payouts(): List<KickstarterPayoutDto> = admin.payoutList()

    @PostMapping("/admin/kickstarter/payouts/generate")
    fun generatePayouts(): List<KickstarterPayoutDto> = admin.generatePayouts()

    @PutMapping("/admin/kickstarter/payouts/{id}")
    fun updatePayout(
        @PathVariable id: Long,
        @Valid @RequestBody body: PayoutUpdateDto,
    ): KickstarterPayoutDto = admin.updatePayout(id, body)

    @GetMapping("/admin/kickstarter/payouts.csv")
    fun payoutsCsv(): ResponseEntity<String> = csvFile("kickstarter-payouts.csv", admin.payoutsCsv())
}
