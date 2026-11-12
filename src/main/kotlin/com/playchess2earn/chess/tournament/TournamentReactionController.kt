package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** The way a reaction gets in; it goes out on the arena's topic (EG-742). */
@RestController
@RequestMapping("/tournaments")
class TournamentReactionController(
    private val reactionService: TournamentReactionService,
    private val userService: UserService,
) {
    @PostMapping("/{tournamentId}/reactions")
    fun react(
        authentication: Authentication,
        @PathVariable tournamentId: String,
        @Valid @RequestBody dto: TournamentReactionDto,
    ): ResponseEntity<Void> {
        val user = userService.getAuthenticatedUser(authentication)

        // Sent or dropped, the answer is the same — see the service.
        val _ = reactionService.react(user.id!!, tournamentId, dto.kind!!)

        return ResponseEntity.noContent().build()
    }
}
