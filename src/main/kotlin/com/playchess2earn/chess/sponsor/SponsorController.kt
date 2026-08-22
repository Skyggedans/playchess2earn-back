package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorDirectoryEntryDto
import com.playchess2earn.chess.sponsor.dto.SponsorPackageDto
import com.playchess2earn.chess.sponsor.dto.SponsorPublicDto
import org.springframework.data.domain.PageRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The public face of a brand.
 *
 * Every path here is `permitAll`: a brand page is a marketing surface that has
 * to render for a signed-out visitor and be crawlable, and the packages catalog
 * is what a prospective sponsor reads before they have an account at all.
 *
 * `/sponsors/packages` is a literal and is registered in `WebSecurityConfig`
 * **before** `/sponsors/{slug}` — the same ordering trap `/tournaments/calendar`
 * and `/referral/leaderboard` already document.
 */
@RestController
@RequestMapping("/sponsors")
class SponsorController(
    private val sponsorService: SponsorService,
    private val sponsorQueryService: SponsorQueryService,
) {
    @GetMapping
    fun directory(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "24") size: Int,
    ): List<SponsorDirectoryEntryDto> =
        sponsorService.directory(PageRequest.of(page.coerceAtLeast(0), size.coerceIn(1, MAX_PAGE_SIZE)))

    @GetMapping("/packages")
    fun packages(): List<SponsorPackageDto> = sponsorService.packages()

    @GetMapping("/{slug}")
    fun page(@PathVariable slug: String): SponsorPublicDto = sponsorQueryService.publicPage(slug)

    private companion object {
        const val MAX_PAGE_SIZE = 60
    }
}
