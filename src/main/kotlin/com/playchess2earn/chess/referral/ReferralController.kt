package com.playchess2earn.chess.referral

import com.playchess2earn.chess.referral.dto.*
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.shared.util.ClientIpUtil
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*


@RestController
class ReferralController(
    private val referralService: ReferralService,
    private val referralQueryService: ReferralQueryService,
    private val userService: UserService,
) {
    @GetMapping("/user/@me/referrals")
    fun summary(authentication: Authentication): ReferralSummaryDto =
        referralQueryService.getSummary(userService.getAuthenticatedUser(authentication))

    @GetMapping("/user/@me/referrals/invites")
    fun invites(authentication: Authentication): List<ReferralInviteDto> =
        referralQueryService.getInvites(userService.getAuthenticatedUser(authentication))

    @GetMapping("/user/@me/referrals/history")
    fun history(authentication: Authentication): List<ReferralHistoryEntryDto> =
        referralQueryService.getHistory(userService.getAuthenticatedUser(authentication))

    @PutMapping("/user/@me/referrals/privacy")
    fun setPrivacy(
        authentication: Authentication,
        @Valid @RequestBody dto: ReferralPrivacyDto,
    ): ReferralSummaryDto {
        val user = userService.getAuthenticatedUser(authentication)

        referralService.setLeaderboardPrivacy(user, dto.leaderboardPrivacy)

        return referralQueryService.getSummary(user)
    }

    @GetMapping("/referral/leaderboard")
    fun leaderboard(authentication: Authentication): ReferralLeaderboardDto =
        referralQueryService.getLeaderboard(userService.getAuthenticatedUser(authentication))

    @PostMapping("/referral/claim")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun claim(authentication: Authentication, @Valid @RequestBody dto: ReferralClaimDto) {
        referralService.attribute(userService.getAuthenticatedUser(authentication), dto.code)
    }

    @GetMapping("/referral/{code}")
    fun preview(@PathVariable code: String): ReferralPreviewDto =
        referralQueryService.getPreview(code)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such referral code")

    /**
     * Records a link open for the funnel. Always 204, even for a code that does
     * not exist: this is public and unauthenticated, and a distinguishable
     * response would turn it into a code oracle for no gain.
     */
    @PostMapping("/referral/{code}/visit")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun visit(@PathVariable code: String, request: HttpServletRequest) {
        referralService.recordVisit(
            code = code,
            ip = ClientIpUtil.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )
    }
}
