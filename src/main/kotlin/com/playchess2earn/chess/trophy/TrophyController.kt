package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.trophy.dto.TrophyDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/user/{userId}")
class TrophyController(
    private val trophyQueryService: TrophyQueryService,
) {
    @GetMapping("/trophies")
    fun trophies(@PathVariable userId: Long): List<TrophyDto> =
        trophyQueryService.getTrophies(userId)
}
