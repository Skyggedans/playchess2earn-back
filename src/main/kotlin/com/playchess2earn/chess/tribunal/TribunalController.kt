package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.dto.FairPlayDossierDto
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.tribunal.dto.AppealRequest
import com.playchess2earn.chess.tribunal.dto.AppealStateDto
import com.playchess2earn.chess.tribunal.dto.CalibrationResultDto
import com.playchess2earn.chess.tribunal.dto.CalibrationSessionDto
import com.playchess2earn.chess.tribunal.dto.CalibrationStateDto
import com.playchess2earn.chess.tribunal.dto.CastVoteRequest
import com.playchess2earn.chess.tribunal.dto.ModeratorBondDto
import com.playchess2earn.chess.tribunal.dto.SubmitCalibrationRequest
import com.playchess2earn.chess.tribunal.dto.TribunalArchivePageDto
import com.playchess2earn.chess.tribunal.dto.TribunalCaseDto
import com.playchess2earn.chess.tribunal.dto.TribunalModeratorStatusDto
import com.playchess2earn.chess.tribunal.dto.TribunalResolvedCaseDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/tribunal")
class TribunalController(
    private val tribunalService: TribunalService,
    private val tribunalQueryService: TribunalQueryService,
    private val tribunalModeratorService: TribunalModeratorService,
    private val calibrationService: CalibrationService,
    private val moderatorBondService: ModeratorBondService,
    private val userService: UserService,
) {
    /** Open cases (public). Per-viewer review flags when the caller is signed in. */
    @GetMapping("/cases")
    fun openCases(authentication: Authentication?): List<TribunalCaseDto> = tribunalQueryService.openCases(viewerNickname(authentication))

    /**
     * One page of the public verdict archive, newest first (EG-657).
     *
     * Every parameter is optional and a request with none of them answers the
     * newest page, so a client that predates the window still works. [after]
     * is a cursor the previous page issued; a page number is deliberately not
     * offered, because a case resolved between two reads would shift an offset
     * window under the reader.
     */
    @GetMapping("/archive")
    fun archive(
        @RequestParam(required = false) from: Long?,
        @RequestParam(required = false) to: Long?,
        @RequestParam(required = false) after: String?,
        @RequestParam(required = false) size: Int?,
    ): TribunalArchivePageDto =
        tribunalQueryService.archive(
            from = from,
            to = to,
            after = after,
            size = size ?: TribunalQueryService.ARCHIVE_PAGE_SIZE,
        )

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

    /**
     * Where the caller stands on the calibration test, or 204 when they have
     * never sat it — the `myAppeal` precedent.
     *
     * Deliberately NOT behind `hasAuthority(MODERATOR)`: a candidate sitting
     * the test is by definition not a moderator yet, and the role on this path
     * would lock out exactly the people it exists for. The permitAll rules
     * under `/tribunal` are all literals, so these six fall through to
     * `anyRequest authenticated`, which is what is wanted.
     */
    @GetMapping("/calibration")
    fun calibrationState(authentication: Authentication): ResponseEntity<CalibrationStateDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return calibrationService.state(user.id!!)?.let { ResponseEntity.ok(it) }
            ?: ResponseEntity.noContent().build()
    }

    /** Start a sitting, or resume the one already in flight. */
    @PostMapping("/calibration")
    fun startCalibration(authentication: Authentication): CalibrationSessionDto {
        val user = userService.getAuthenticatedUser(authentication)

        return calibrationService.start(user.id!!, user.nickname)
    }

    @PostMapping("/calibration/{sessionId}")
    fun submitCalibration(
        authentication: Authentication,
        @PathVariable sessionId: Long,
        @Valid @RequestBody request: SubmitCalibrationRequest,
    ): CalibrationResultDto {
        val user = userService.getAuthenticatedUser(authentication)

        return calibrationService.submit(user.id!!, sessionId, request.answers)
    }

    @GetMapping("/bond")
    fun bond(authentication: Authentication): ModeratorBondDto {
        val user = userService.getAuthenticatedUser(authentication)

        return moderatorBondService.state(user.id!!)
    }

    @PostMapping("/bond")
    fun postBond(authentication: Authentication): ModeratorBondDto {
        val user = userService.getAuthenticatedUser(authentication)

        return moderatorBondService.post(user.id!!)
    }

    /** Retire: drop the role and settle the bond. */
    @DeleteMapping("/bond")
    fun retire(authentication: Authentication): ModeratorBondDto {
        val user = userService.getAuthenticatedUser(authentication)

        return moderatorBondService.retire(user.id!!)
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

        // The saved User is not needed: the status below is read afresh, so nothing chains off it.
        val _ = tribunalModeratorService.becomeModerator(user.id!!)

        return tribunalQueryService.moderatorStatus(user.id!!)
    }

    private fun viewerNickname(authentication: Authentication?): String? {
        val principal = authentication?.principal

        return if (principal is UserPrincipal) principal.user.nickname else null
    }
}
