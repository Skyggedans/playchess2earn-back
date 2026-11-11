package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.tournament.dto.TournamentBoardDto
import com.playchess2earn.chess.tournament.dto.TournamentByCodeDto
import com.playchess2earn.chess.tournament.dto.TournamentConfigDto
import com.playchess2earn.chess.tournament.dto.TournamentCreateDto
import com.playchess2earn.chess.tournament.dto.TournamentDayDto
import com.playchess2earn.chess.tournament.dto.TournamentDetailDto
import com.playchess2earn.chess.tournament.dto.TournamentEligibilityDto
import com.playchess2earn.chess.tournament.dto.TournamentJoinDto
import com.playchess2earn.chess.tournament.dto.TournamentLeaderRowDto
import com.playchess2earn.chess.tournament.dto.TournamentRecordDto
import com.playchess2earn.chess.tournament.dto.TournamentPageDto
import com.playchess2earn.chess.tournament.dto.TournamentReachDto
import com.playchess2earn.chess.tournament.dto.TournamentStandingsPageDto
import com.playchess2earn.chess.user.UserService
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/**
 * The tournaments HTTP surface.
 *
 * Reads are public so a shared link lands for a guest and the lobby renders
 * before sign-in; writes authenticate. Authorization itself lives in
 * `WebSecurityConfig`, which authenticates anything not explicitly permitted —
 * note that the literal `calendar` and `by-code` rules there must precede
 * `/tournaments/{id}` or the id pattern swallows them.
 *
 * Schedule windows arrive as absolute epoch millis. The client owns the
 * timezone; the server does no timezone arithmetic at all, which is what keeps
 * Day / Week / Month one query instead of three.
 */
@RestController
@RequestMapping("/tournaments")
class TournamentController(
    private val tournamentService: TournamentService,
    private val tournamentQueryService: TournamentQueryService,
    private val userService: UserService,
    private val visitService: TournamentVisitService,
    private val tournamentBroadcaster: TournamentBroadcaster,
) {
    @GetMapping
    fun schedule(
        authentication: Authentication?,
        @RequestParam from: Long,
        @RequestParam to: Long,
        @RequestParam(required = false) variant: GameVariant?,
        @RequestParam(required = false) speed: Speed?,
        @RequestParam(required = false) source: TournamentSource?,
        @RequestParam(required = false) prizeModel: TournamentPrizeModel?,
        @RequestParam(required = false) minDurationMins: Int?,
        @RequestParam(required = false) maxDurationMins: Int?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false, defaultValue = "false") joinedOnly: Boolean,
        @RequestParam(required = false, defaultValue = "0") page: Int,
        @RequestParam(required = false, defaultValue = "50") size: Int,
    ): TournamentPageDto =
        tournamentQueryService.getSchedule(
            filter =
                TournamentScheduleFilter(
                    from = Instant.ofEpochMilli(from),
                    to = Instant.ofEpochMilli(to),
                    variant = variant,
                    speed = speed,
                    source = source,
                    prizeModel = prizeModel,
                    minDurationMins = minDurationMins,
                    maxDurationMins = maxDurationMins,
                    query = q,
                    joinedOnly = joinedOnly,
                ),
            viewerId = viewerId(authentication),
            page = page,
            size = size.coerceIn(1, MAX_PAGE_SIZE),
        )

    @GetMapping("/calendar")
    fun calendar(
        authentication: Authentication?,
        @RequestParam from: Long,
        @RequestParam to: Long,
    ): List<TournamentDayDto> =
        tournamentQueryService.getCalendar(
            from = Instant.ofEpochMilli(from),
            to = Instant.ofEpochMilli(to),
            viewerId = viewerId(authentication),
        )

    /** Who has earned the most across the schedule. Public. */
    @GetMapping("/leaderboard")
    fun leaderboard(
        @RequestParam(required = false) speed: Speed?,
        @RequestParam(required = false, defaultValue = "10") limit: Int,
    ): List<TournamentLeaderRowDto> =
        tournamentQueryService.getLeaderboard(speed, limit.coerceIn(1, MAX_PAGE_SIZE))

    /** The signed-in player's own tournament record. */
    @GetMapping("/record/@me")
    fun record(
        authentication: Authentication,
    ): TournamentRecordDto = tournamentQueryService.getRecord(userService.getAuthenticatedUser(authentication))

    /**
     * The server-owned terms of creating a tournament — rake, split, bounds, and
     * whether money tournaments are switched on at all. Public, because the
     * wizard has to know before it can offer anything.
     */
    @GetMapping("/config")
    fun config(): TournamentConfigDto = tournamentService.config()

    /** Resolves a `/t/{slug}` invite link to the tournament it points at. */
    @GetMapping("/by-code/{slug}")
    fun byCode(
        @PathVariable slug: String,
    ): TournamentByCodeDto = TournamentByCodeDto(id = tournamentQueryService.resolveSlug(slug).id)

    /**
     * What this tournament is reaching — the sponsor panel's numbers. Public,
     * as the design marks it: these are counts anyone watching can see anyway.
     */
    @GetMapping("/{tournamentId}/reach")
    fun reach(
        @PathVariable tournamentId: String,
    ): TournamentReachDto = tournamentQueryService.getReach(tournamentId)

    @GetMapping("/{tournamentId}")
    fun tournament(
        authentication: Authentication?,
        @PathVariable tournamentId: String,
        request: HttpServletRequest,
    ): TournamentDetailDto {
        val detail =
            tournamentQueryService.getTournament(
                tournamentId,
                tournamentQueryService.viewerOrNull(viewerId(authentication)),
            )

        // Counted where the page is actually read, so the client needs no extra
        // call and cannot forget to make it — but only once the tournament has
        // resolved, or a crawler walking random ids would inflate the figure a
        // sponsor reads. Best-effort: the service swallows its own failures,
        // because a page must not 500 over a counter.
        visitService.record(tournamentId, request)

        return detail
    }

    @GetMapping("/{tournamentId}/standings")
    fun standings(
        authentication: Authentication?,
        @PathVariable tournamentId: String,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false, defaultValue = "0") page: Int,
        @RequestParam(required = false, defaultValue = "25") size: Int,
    ): TournamentStandingsPageDto =
        tournamentQueryService.getStandings(
            tournamentId = tournamentId,
            viewerId = viewerId(authentication),
            query = q,
            page = page,
            size = size.coerceIn(1, MAX_PAGE_SIZE),
        )

    /** The boards the arena has in play right now. Public, like the page. */
    @GetMapping("/{tournamentId}/boards")
    fun boards(
        @PathVariable tournamentId: String,
    ): List<TournamentBoardDto> = tournamentQueryService.getBoards(tournamentId)

    @GetMapping("/{tournamentId}/eligibility")
    fun eligibility(
        authentication: Authentication,
        @PathVariable tournamentId: String,
    ): TournamentEligibilityDto = tournamentQueryService.getEligibility(tournamentId, userService.getAuthenticatedUser(authentication))

    @PostMapping
    fun create(
        authentication: Authentication,
        @Valid @RequestBody dto: TournamentCreateDto,
    ): TournamentDetailDto {
        val organizer = userService.getAuthenticatedUser(authentication)
        val created = tournamentService.create(organizer, dto)
        val detail = tournamentQueryService.getTournament(created.id, organizer)

        // Said once, here, rather than stored: it is a fact about this request,
        // not about the tournament, and every later read of the same row would
        // otherwise keep repeating it.
        if (created.prizeModel == dto.prizeModel) return detail

        return detail.copy(prize = detail.prize.copy(downgradedFromPaid = true))
    }

    @PostMapping("/{tournamentId}/join")
    fun join(
        authentication: Authentication,
        @PathVariable tournamentId: String,
        @RequestBody(required = false) dto: TournamentJoinDto?,
    ): TournamentDetailDto {
        val user = userService.getAuthenticatedUser(authentication)

        tournamentService.join(user, tournamentId, dto?.inviteToken)

        // After the service has returned, so after its transaction: the frame
        // counts the new entrant, and a page left open sees the field change.
        publishStandings(tournamentId)

        return tournamentQueryService.getTournament(tournamentId, user)
    }

    @DeleteMapping("/{tournamentId}/join")
    fun leave(
        authentication: Authentication,
        @PathVariable tournamentId: String,
    ): TournamentDetailDto {
        val user = userService.getAuthenticatedUser(authentication)

        tournamentService.leave(user, tournamentId)

        publishStandings(tournamentId)

        return tournamentQueryService.getTournament(tournamentId, user)
    }

    /**
     * Sends the scoreboard as it now stands to everyone watching.
     *
     * Read by the query service, published from here: that service is
     * read-only as a class and this method has no transaction of its own, so
     * `publishSnapshot` would publish inside a read-only one — and the event
     * publication's own row is an INSERT Postgres then refuses, which turned a
     * committed join into a 500 (EG-735). With no transaction around it the
     * after-commit listener's fallback sends the frame at once, which is right:
     * what it describes is already committed.
     */
    private fun publishStandings(tournamentId: String) {
        tournamentQueryService.snapshotOf(tournamentId)?.let(tournamentBroadcaster::publishStandings)
    }

    /**
     * Be told when this one starts, without entering it.
     *
     * A seat is not a prerequisite for a nudge: the Watch hub's quiet-hours
     * schedule is read by people deciding whether to turn up at all.
     */
    @PostMapping("/{tournamentId}/remind")
    fun remind(
        authentication: Authentication,
        @PathVariable tournamentId: String,
    ): TournamentDetailDto {
        val user = userService.getAuthenticatedUser(authentication)

        tournamentService.remindMe(user, tournamentId)

        return tournamentQueryService.getTournament(tournamentId, user)
    }

    @DeleteMapping("/{tournamentId}/remind")
    fun forget(
        authentication: Authentication,
        @PathVariable tournamentId: String,
    ): TournamentDetailDto {
        val user = userService.getAuthenticatedUser(authentication)

        tournamentService.forgetMe(user, tournamentId)

        return tournamentQueryService.getTournament(tournamentId, user)
    }

    @PostMapping("/{tournamentId}/pause")
    fun pause(
        authentication: Authentication,
        @PathVariable tournamentId: String,
    ): TournamentDetailDto {
        val user = userService.getAuthenticatedUser(authentication)

        tournamentService.pause(user, tournamentId)

        return tournamentQueryService.getTournament(tournamentId, user)
    }

    @PostMapping("/{tournamentId}/resume")
    fun resume(
        authentication: Authentication,
        @PathVariable tournamentId: String,
    ): TournamentDetailDto {
        val user = userService.getAuthenticatedUser(authentication)

        tournamentService.resume(user, tournamentId)

        return tournamentQueryService.getTournament(tournamentId, user)
    }

    @PostMapping("/{tournamentId}/cancel")
    fun cancel(
        authentication: Authentication,
        @PathVariable tournamentId: String,
    ): TournamentDetailDto {
        val user = userService.getAuthenticatedUser(authentication)

        tournamentService.cancel(user, tournamentId)

        return tournamentQueryService.getTournament(tournamentId, user)
    }

    /** The lobby and the tournament page are public, so an anonymous caller simply has no own row. */
    private fun viewerId(authentication: Authentication?): Long? = (authentication?.principal as? UserPrincipal)?.id

    private companion object {
        const val MAX_PAGE_SIZE = 100
    }
}
