package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.reputation.dto.ReputationDto
import com.playchess2earn.chess.reputation.dto.ReputationEventDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/user/{userId}")
class ReputationController(
    private val reputationQueryService: ReputationQueryService,
) {
    @GetMapping("/reputation")
    fun reputation(@PathVariable userId: Long): ReputationDto =
        reputationQueryService.getReputation(userId)

    @GetMapping("/reputation/events")
    fun events(@PathVariable userId: Long): List<ReputationEventDto> =
        reputationQueryService.getEvents(userId)
}
