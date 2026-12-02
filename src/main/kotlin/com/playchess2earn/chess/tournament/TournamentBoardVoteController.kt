package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** "Who wins?" on the live boards of an arena (EG-870). */
@RestController
@RequestMapping("/tournaments")
class TournamentBoardVoteController(
    private val voteService: TournamentBoardVoteService,
    private val userService: UserService,
) {
    /** The split on every board in play. Public, like the boards themselves. */
    @GetMapping("/{tournamentId}/votes")
    fun votes(
        authentication: Authentication?,
        @PathVariable tournamentId: String,
    ): List<TournamentBoardVoteDto> =
        voteService.tallies(tournamentId, (authentication?.principal as? UserPrincipal)?.id)

    @PostMapping("/{tournamentId}/boards/{gameId}/vote")
    fun vote(
        authentication: Authentication,
        @PathVariable tournamentId: String,
        @PathVariable gameId: String,
        @Valid @RequestBody dto: TournamentBoardVoteRequestDto,
    ): TournamentBoardVoteDto {
        val user = userService.getAuthenticatedUser(authentication)

        return voteService.vote(user.id!!, tournamentId, gameId, dto.pick!!)
    }
}
