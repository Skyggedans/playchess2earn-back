package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.sponsor.dto.SponsorBeaconBatchDto
import com.playchess2earn.chess.sponsor.dto.SponsorDirectoryEntryDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionTemplateDto
import com.playchess2earn.chess.sponsor.dto.SponsorPackageDto
import com.playchess2earn.chess.sponsor.dto.SponsorPlacementDto
import com.playchess2earn.chess.sponsor.dto.SponsorPublicDto
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.data.domain.PageRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/**
 * The public face of a brand.
 *
 * Every path here is `permitAll`: a brand page is a marketing surface that has
 * to render for a signed-out visitor and be crawlable, and the packages catalog
 * is what a prospective sponsor reads before they have an account at all.
 *
 * `/sponsors/packages`, `/sponsors/placements` and `/sponsors/mission-templates`
 * are literals and are registered in `WebSecurityConfig` **before**
 * `/sponsors/{slug}` — the same ordering trap `/tournaments/calendar` and
 * `/referral/leaderboard` already document — and reserved as brand slugs, so
 * no brand can be given an address its page could never be opened at.
 */
@RestController
@RequestMapping("/sponsors")
class SponsorController(
    private val sponsorService: SponsorService,
    private val sponsorQueryService: SponsorQueryService,
    private val analyticsService: SponsorAnalyticsService,
    private val beaconService: SponsorBeaconService,
    private val missionCatalog: MissionCatalog,
) {
    @GetMapping
    fun directory(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "24") size: Int,
    ): List<SponsorDirectoryEntryDto> =
        sponsorService.directory(PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE)))

    @GetMapping("/packages")
    fun packages(): List<SponsorPackageDto> = sponsorService.packages()

    @GetMapping("/placements")
    fun placements(): List<SponsorPlacementDto> = sponsorService.placements()

    /**
     * What a brand may buy, for a visitor who has no brand yet (EG-599): the
     * same list a signed-in brand reads at `/brands/mission-templates`.
     */
    @GetMapping("/mission-templates")
    fun missionTemplates(): List<SponsorMissionTemplateDto> = missionCatalog.templates()

    @GetMapping("/{slug}")
    fun page(@PathVariable slug: String): SponsorPublicDto = sponsorQueryService.publicPage(slug)

    /**
     * One open of a brand page.
     *
     * 204 whatever happens, including for a slug that does not exist: a
     * distinguishable response would turn this into an oracle for which brands
     * are negotiating with us.
     */
    @PostMapping("/{slug}/visit")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun visit(@PathVariable slug: String, request: HttpServletRequest) {
        analyticsService.record(slug, SponsorVisitKind.PAGE, request)
    }

    /** One copy of the brand's promo code. A copy, never a redemption. */
    @PostMapping("/{slug}/perk/copy")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun perkCopy(@PathVariable slug: String, request: HttpServletRequest) {
        analyticsService.record(slug, SponsorVisitKind.PERK_COPY, request)
    }

    /**
     * A batch of impressions and clicks from the client's sponsor beacon
     * (EG-785). 204 whatever is in it, for the reason [visit] gives; what is
     * dropped and why is [SponsorBeaconService.record]'s.
     */
    @PostMapping("/beacon")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun beacon(
        @Valid @RequestBody body: SponsorBeaconBatchDto,
        request: HttpServletRequest,
    ) {
        beaconService.record(body.events, ClientIpUtil.resolve(request), request.getHeader("User-Agent"))
    }

    private companion object {
        const val MAX_PAGE_SIZE = 60
    }
}
