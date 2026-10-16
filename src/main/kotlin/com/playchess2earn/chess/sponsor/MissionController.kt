package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.sponsor.dto.ConsentOfferDto
import com.playchess2earn.chess.sponsor.dto.MediaConsentGrantDto
import com.playchess2earn.chess.sponsor.dto.MediaConsentOfferDto
import com.playchess2earn.chess.sponsor.dto.MissionClaimDto
import com.playchess2earn.chess.sponsor.dto.MissionPayoutSummaryDto
import com.playchess2earn.chess.sponsor.dto.QuizAnswersDto
import com.playchess2earn.chess.sponsor.dto.QuizAttemptDto
import com.playchess2earn.chess.sponsor.dto.QuizResultDto
import com.playchess2earn.chess.sponsor.dto.SponsorConsentDto
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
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
    private val quizService: SponsorQuizService,
    private val consentService: SponsorConsentService,
    private val userService: UserService,
) {
    @GetMapping
    fun mine(authentication: Authentication): List<MissionClaimDto> =
        missionService.openClaims(authentication.userId())

    /**
     * What one tournament's missions have paid out. Public.
     *
     * The exception to this controller's per-player rule, and deliberately so:
     * an aggregate teaches a farm account nothing it could act on, and the
     * block that reads it sits on a page a guest can already open.
     */
    @GetMapping("/summary")
    fun summary(@RequestParam tournamentId: String): MissionPayoutSummaryDto =
        missionService.payoutSummary(tournamentId)

    @PostMapping("/claims/{claimId}")
    fun claim(authentication: Authentication, @PathVariable claimId: Long): MissionClaimDto =
        missionService.claim(authentication.userId(), claimId)

    /**
     * The quiz, without its answer key.
     *
     * A 404 covers every reason at once — no such mission, not approved, not
     * eligible — because telling a farm account which of those it was is
     * telling it what to fix.
     */
    @GetMapping("/{missionId}/quiz")
    fun quiz(authentication: Authentication, @PathVariable missionId: Long): QuizAttemptDto =
        quizService.attempt(authentication.userId(), missionId)

    /** Graded here. The answers never travelled the other way. */
    @PostMapping("/{missionId}/quiz")
    fun answer(
        authentication: Authentication,
        @PathVariable missionId: Long,
        @RequestBody dto: QuizAnswersDto,
    ): QuizResultDto = quizService.grade(authentication.userId(), missionId, dto)

    /** What a brand is asking for, in the words the player would agree to. */
    @GetMapping("/{missionId}/consent")
    fun consentOffer(authentication: Authentication, @PathVariable missionId: Long): ConsentOfferDto =
        consentService.offer(authentication.userId(), missionId)

    @PostMapping("/{missionId}/consent")
    fun grantConsent(
        authentication: Authentication,
        @PathVariable missionId: Long,
        request: HttpServletRequest,
    ): SponsorConsentDto = consentService.grant(
        authentication.userId(),
        missionId,
        // What surface it came from and which client sent it. Not an IP: this
        // proves a consent happened, it does not track anybody.
        evidence = "web:${request.getHeader("User-Agent").orEmpty().take(180)}",
    )

    /**
     * What a prize winner of this event may let its brand do with their name
     * (EG-604). An empty list, not an error, for everybody else: the event
     * page asks on every visit and shows the card only when there is
     * something to ask.
     */
    @GetMapping("/media-consents")
    fun mediaConsentOffers(
        authentication: Authentication,
        @RequestParam tournamentId: String,
    ): List<MediaConsentOfferDto> = consentService.mediaOffers(authentication.userId(), tournamentId)

    /** A prize winner agreeing to be named by the brand behind a campaign. Withdrawn like any consent. */
    @PostMapping("/media-consents")
    fun grantMediaConsent(
        authentication: Authentication,
        @Valid @RequestBody dto: MediaConsentGrantDto,
        request: HttpServletRequest,
    ): SponsorConsentDto = consentService.grantMedia(
        authentication.userId(),
        dto.campaignId,
        dto.purpose,
        // As for the newsletter: the surface and the client, never an IP.
        evidence = "web:${request.getHeader("User-Agent").orEmpty().take(180)}",
    )

    /** Everything this player has agreed to, withdrawn or not. */
    @GetMapping("/consents")
    fun consents(authentication: Authentication): List<SponsorConsentDto> =
        consentService.mine(authentication.userId())

    /** One click, recorded, and what was already paid stays paid. */
    @DeleteMapping("/consents/{consentId}")
    fun withdraw(authentication: Authentication, @PathVariable consentId: Long): SponsorConsentDto =
        consentService.withdraw(authentication.userId(), consentId)

    private fun Authentication.userId(): Long =
        userService.getAuthenticatedUser(this).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
