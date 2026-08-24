package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.MissionClaimDto
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The player's side of sponsor missions.
 *
 * Under `/missions` rather than `/brands`: this is not the brand's workspace,
 * it is a person collecting what they earned, and the two have different
 * audiences and different auth stories.
 *
 * There is no "list every mission" endpoint. A player sees the ones they are
 * eligible for and have made progress on — the card renders only what they can
 * earn, which is the anti-farm rule from the design's board 4: a farm account
 * must not learn what it is missing.
 */
@RestController
@RequestMapping("/missions")
class MissionController(
    private val missionService: MissionService,
    private val userService: UserService,
) {
    @GetMapping
    fun mine(authentication: Authentication): List<MissionClaimDto> =
        missionService.openClaims(authentication.userId()).map(missionService::toClaimDto)

    @PostMapping("/claims/{claimId}")
    fun claim(authentication: Authentication, @PathVariable claimId: Long): MissionClaimDto =
        missionService.toClaimDto(missionService.claim(authentication.userId(), claimId))

    private fun Authentication.userId(): Long =
        userService.getAuthenticatedUser(this).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
