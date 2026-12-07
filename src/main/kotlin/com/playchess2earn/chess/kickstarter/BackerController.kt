package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.AdminBackerDto
import com.playchess2earn.chess.kickstarter.dto.BackerImportResultDto
import com.playchess2earn.chess.kickstarter.dto.BackerLinkConfirmDto
import com.playchess2earn.chess.kickstarter.dto.BackerLinkRequestDto
import com.playchess2earn.chess.kickstarter.dto.BackerWallDto
import com.playchess2earn.chess.kickstarter.dto.BackerWallSettingsDto
import com.playchess2earn.chess.kickstarter.dto.BadgeTiersDto
import com.playchess2earn.chess.kickstarter.dto.MyBackerDto
import com.playchess2earn.chess.kickstarter.dto.toAdminDto
import com.playchess2earn.chess.kickstarter.dto.toDto
import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.user.UserService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** Kickstarter backers (EG-877): the wall, an account's link and badge, and the admin import. */
@RestController
class BackerController(
    private val service: BackerService,
    private val backers: BackerRepository,
    private val userService: UserService,
) {
    /** Public: only backers who chose to be shown, and never an email or an amount. */
    @GetMapping("/kickstarter/backers")
    fun wall(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(required = false) q: String?,
    ): BackerWallDto = service.wall(page, q)

    @GetMapping("/kickstarter/backer/me")
    fun mine(authentication: Authentication): MyBackerDto {
        val user = userService.getAuthenticatedUser(authentication)

        return service.mine(user.id!!, user.email, user.emailConfirmedAt != null)
    }

    /** Always 204: the answer must not say whether an email backed. */
    @PostMapping("/kickstarter/backer/link")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun requestLink(
        authentication: Authentication,
        @Valid @RequestBody body: BackerLinkRequestDto,
        request: HttpServletRequest,
    ) = service.requestLink(userService.getAuthenticatedUser(authentication).id!!, body.email, ClientIpUtil.resolve(request))

    @PostMapping("/kickstarter/backer/link/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun confirmLink(
        authentication: Authentication,
        @Valid @RequestBody body: BackerLinkConfirmDto,
    ) = service.confirmLink(userService.getAuthenticatedUser(authentication).id!!, body.code)

    @PutMapping("/kickstarter/backer/me/wall")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun updateWall(
        authentication: Authentication,
        @Valid @RequestBody body: BackerWallSettingsDto,
    ) = service.updateWall(userService.getAuthenticatedUser(authentication).id!!, body.showPublicly, body.publicName)

    @PostMapping("/admin/kickstarter/backers/import", consumes = ["text/csv", "text/plain"])
    fun import(
        @RequestBody csv: String,
    ): BackerImportResultDto = service.import(csv)

    @GetMapping("/admin/kickstarter/backers")
    fun list(): List<AdminBackerDto> = backers.findAll().sortedBy { it.email }.map { it.toAdminDto() }

    @GetMapping("/admin/kickstarter/badge-tiers")
    fun badgeTiers(): BadgeTiersDto = BadgeTiersDto(service.badgeTiers().map { it.toDto() })

    @PutMapping("/admin/kickstarter/badge-tiers")
    fun saveBadgeTiers(
        @Valid @RequestBody body: BadgeTiersDto,
    ): BadgeTiersDto =
        BadgeTiersDto(
            service
                .saveBadgeTiers(body.tiers.map { BackerBadgeTier(tier = it.tier.trim(), label = it.label.trim(), icon = it.icon.trim(), rank = it.rank) })
                .map { it.toDto() },
        )
}
