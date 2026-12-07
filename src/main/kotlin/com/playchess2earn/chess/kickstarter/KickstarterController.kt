package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.InfluencerFunnelDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterCampaignDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterContentDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterLandingDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterPollDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterShareLinkDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterVoteDto
import com.playchess2earn.chess.kickstarter.dto.toDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.user.UserService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/**
 * The Kickstarter campaign's public side (EG-874): the referral redirect, the
 * campaign's state for the landing, and the launch sign-up.
 */
@RestController
class KickstarterController(
    private val redirects: RefRedirectService,
    private val campaign: KickstarterCampaignService,
    private val subscriptions: LaunchSubscriptionService,
) {
    /**
     * Logs the click and sends the visitor on. Never cached: the target moves
     * the day the campaign launches, and a cached 302 would keep sending
     * people to the pre-launch page.
     */
    @GetMapping("/r/{tag}")
    fun redirect(
        @PathVariable tag: String,
        request: HttpServletRequest,
    ): ResponseEntity<Void> {
        val target =
            redirects.redirect(
                tag,
                RefRequest(
                    country = request.getHeader("CF-IPCountry"),
                    userAgent = request.getHeader(HttpHeaders.USER_AGENT),
                    referrer = request.getHeader(HttpHeaders.REFERER),
                ),
            )

        return ResponseEntity
            .status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, target)
            .cacheControl(CacheControl.noStore())
            .build()
    }

    @GetMapping("/kickstarter/campaign")
    fun campaign(): KickstarterCampaignDto = campaign.current().toDto()

    /** Always 204: the answer must not say whether an address is already on the list. */
    @PostMapping("/kickstarter/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun subscribe(
        @Valid @RequestBody body: SubscribeRequest,
        request: HttpServletRequest,
    ) = subscriptions.subscribe(body, ClientIpUtil.resolve(request))

    @PostMapping("/kickstarter/subscriptions/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun confirm(
        @Valid @RequestBody body: ConfirmSubscriptionRequest,
    ) {
        if (!subscriptions.confirm(body.token)) throw ApiException(HttpStatus.NOT_FOUND, "This confirmation link is not valid")
    }
}

/** The campaign's admin side (EG-874). ADMIN only, by the security config. */
@RestController
class KickstarterAdminController(
    private val campaign: KickstarterCampaignService,
    private val stats: KickstarterStatsService,
    private val subscriptions: LaunchSubscriptionRepository,
) {
    @GetMapping("/admin/kickstarter/campaign")
    fun campaign(): KickstarterCampaignDto = campaign.current().toDto()

    @PutMapping("/admin/kickstarter/campaign")
    fun updateCampaign(
        @Valid @RequestBody body: KickstarterCampaignDto,
    ): KickstarterCampaignDto = campaign.update(body).toDto()

    @GetMapping("/admin/kickstarter/funnel")
    fun funnel(): List<InfluencerFunnelDto> = stats.byInfluencer()

    /** Confirmed launch sign-ups, for the launch-day mail. */
    @GetMapping("/admin/kickstarter/subscriptions.csv")
    fun subscriptionsCsv(): ResponseEntity<String> {
        val rows =
            subscriptions.findAllByConfirmedAtIsNotNullOrderByConfirmedAtAscIdAsc().map {
                listOf(it.email, it.refTag.orEmpty(), it.confirmedAt?.toInstant()?.toString().orEmpty()).joinToString(",") { cell -> Csv.cell(cell) }
            }

        return csvFile("launch-subscribers.csv", Csv.document("email,ref_tag,confirmed_at", rows))
    }
}

/** A CSV body the browser saves as [name]. */
fun csvFile(
    name: String,
    body: String,
): ResponseEntity<String> =
    ResponseEntity
        .ok()
        .contentType(MediaType("text", "csv"))
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$name\"")
        .body(body)

/** The landing's reads and its two signed-in or guest actions (EG-876). */
@RestController
class KickstarterLandingController(
    private val landing: KickstarterLandingService,
    private val userService: UserService,
    @param:Value("\${urls.web-client:https://playinchess.com}")
    private val webClientBaseUrl: String,
) {
    /** Public; a signed-in viewer also learns their own vote. */
    @GetMapping("/kickstarter/page")
    fun page(authentication: Authentication?): KickstarterLandingDto = landing.page(viewerId(authentication))

    @PostMapping("/kickstarter/poll/vote")
    fun vote(
        authentication: Authentication?,
        @Valid @RequestBody body: KickstarterVoteDto,
    ): KickstarterPollDto = landing.vote(body.optionIndex, viewerId(authentication), body.email)

    @PostMapping("/kickstarter/share-link")
    fun shareLink(authentication: Authentication): KickstarterShareLinkDto {
        val user = userService.getAuthenticatedUser(authentication)
        val tag = landing.shareTag(user.id!!, user.nickname)

        return KickstarterShareLinkDto(tag = tag, url = "$webClientBaseUrl/r/$tag")
    }

    @GetMapping("/admin/kickstarter/content")
    fun content(): KickstarterContentDto = landing.content()

    @PutMapping("/admin/kickstarter/content")
    fun saveContent(
        @Valid @RequestBody body: KickstarterContentDto,
    ): KickstarterContentDto = landing.saveContent(body)

    private fun viewerId(authentication: Authentication?): Long? =
        authentication
            ?.takeIf { it.isAuthenticated && it !is AnonymousAuthenticationToken }
            ?.let { runCatching { userService.getAuthenticatedUser(it).id }.getOrNull() }
}
