package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.dto.FairPlayDossierDto
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.tribunal.dto.AppealRequest
import com.playchess2earn.chess.tribunal.dto.AppealStateDto
import com.playchess2earn.chess.tribunal.dto.CastVoteRequest
import com.playchess2earn.chess.tribunal.dto.TribunalCaseDto
import com.playchess2earn.chess.tribunal.dto.TribunalModeratorStatusDto
import com.playchess2earn.chess.tribunal.dto.TribunalResolvedCaseDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/tribunal")
class TribunalController(
    private val tribunalService: TribunalService,
    private val tribunalQueryService: TribunalQueryService,
    private val tribunalModeratorService: TribunalModeratorService,
    private val userService: UserService,
) {
    /** Open cases (public). Per-viewer review flags when the caller is signed in. */
    @GetMapping("/cases")
    fun openCases(authentication: Authentication?): List<TribunalCaseDto> = tribunalQueryService.openCases(viewerNickname(authentication))

    @GetMapping("/archive")
    fun archive(): List<TribunalResolvedCaseDto> = tribunalQueryService.archive()

    /**
     * One resolved case (public, like the archive it comes from). Backs the
     * lockout screen's "What happened" card without shipping the whole archive.
     */
    @GetMapping("/archive/{caseId}")
    fun archivedCase(
        @PathVariable caseId: Long,
    ): TribunalResolvedCaseDto = tribunalQueryService.archivedCase(caseId)

    @GetMapping("/count")
    fun count(): Int = tribunalQueryService.openCaseCount()

    /**
     * The detector's working behind a case (MODERATOR only, and while the case is
     * open, only the panel assigned to it — enforced in the query service).
     *
     * This exists because the public case text carries no numbers: publishing
     * thresholds and rates would tell a cheater exactly what to stay under.
     */
    @GetMapping("/cases/{caseId}/dossier")
    fun dossier(
        authentication: Authentication,
        @PathVariable caseId: Long,
    ): FairPlayDossierDto {
        val user = userService.getAuthenticatedUser(authentication)

        return tribunalQueryService.dossier(caseId, user.nickname)
    }

    /** Seal a blind vote (MODERATOR only, enforced in the security config). */
    @PostMapping("/cases/{caseId}/vote")
    fun vote(
        authentication: Authentication,
        @PathVariable caseId: Long,
        @RequestBody request: CastVoteRequest,
    ) {
        val user = userService.getAuthenticatedUser(authentication)

        tribunalService.castVote(user.nickname, caseId, request.choice, request.rationale)
    }

    /**
     * File the one appeal a case gets.
     *
     * No security rule of its own: `anyRequest().authenticated()` covers it, and
     * the only person who may appeal is checked in the service against the case's
     * own accused — a URL rule could not express that.
     */
    @PostMapping("/cases/{caseId}/appeal")
    fun appeal(
        authentication: Authentication,
        @PathVariable caseId: Long,
        @Valid @RequestBody request: AppealRequest,
    ): AppealStateDto {
        val user = userService.getAuthenticatedUser(authentication)

        tribunalService.openAppeal(caseId, user.nickname, request.statement)

        return tribunalQueryService.appealState(caseId, user.nickname)
    }

    /** Whether this case can be appealed, and how the filed appeal is going. Accused only. */
    @GetMapping("/cases/{caseId}/appeal")
    fun appealState(
        authentication: Authentication,
        @PathVariable caseId: Long,
    ): AppealStateDto {
        val user = userService.getAuthenticatedUser(authentication)

        return tribunalQueryService.appealState(caseId, user.nickname)
    }

    /**
     * The caller's own most recent appeal, if they have one.
     *
     * 204 rather than 404 when they have never appealed: "you have no appeal" is a
     * fact about the account, not a missing resource, and the screen renders an
     * honest empty state from it.
     */
    @GetMapping("/appeal/me")
    fun myAppeal(authentication: Authentication): ResponseEntity<AppealStateDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return tribunalQueryService.myLatestAppeal(user.nickname)
            ?.let { ResponseEntity.ok(it) }
            ?: ResponseEntity.noContent().build()
    }

    @GetMapping("/moderator/me")
    fun moderatorStatus(authentication: Authentication): TribunalModeratorStatusDto {
        val user = userService.getAuthenticatedUser(authentication)

        return tribunalQueryService.moderatorStatus(user.id!!)
    }

    @PostMapping("/moderator")
    fun becomeModerator(authentication: Authentication): TribunalModeratorStatusDto {
        val user = userService.getAuthenticatedUser(authentication)

        tribunalModeratorService.becomeModerator(user.id!!)

        return tribunalQueryService.moderatorStatus(user.id!!)
    }

    private fun viewerNickname(authentication: Authentication?): String? {
        val principal = authentication?.principal

        return if (principal is UserPrincipal) principal.user.nickname else null
    }
}
