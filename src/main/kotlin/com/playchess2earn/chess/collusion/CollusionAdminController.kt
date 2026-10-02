package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.collusion.dto.AccountLinkClusterDto
import com.playchess2earn.chess.collusion.dto.CollusionCasesOpenedDto
import com.playchess2earn.chess.collusion.dto.CollusionFindingDto
import com.playchess2earn.chess.collusion.dto.CollusionPairDossierDto
import com.playchess2earn.chess.collusion.dto.CollusionReviewRequest
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.Date

/**
 * The admin view of collusion findings — and the **only** path from a finding to
 * a Tribunal case.
 *
 * Everything here carries linkage evidence: crypto addresses, IP addresses,
 * browser strings. Tribunal moderators are ordinary players with 500 games and
 * 90 reputation, so none of it may reach them; that constraint is what splits
 * this from the panel-facing dossier rather than being one endpoint with a flag.
 *
 * Case opening is manual by design. The engine detector still runs in shadow
 * mode months after shipping; a detector that would accuse *pairs* on the
 * strength of people's payment addresses has even less business firing on its
 * own before its distribution is known.
 *
 * Authorised by ADMIN rules in `WebSecurityConfig`, matching how
 * `/admin/withdrawals` is secured.
 */
@RestController
@RequestMapping("/admin/collusion")
class CollusionAdminController(
    private val queryService: CollusionQueryService,
    private val findingRepository: CollusionFindingRepository,
    private val addressRepository: CollusionAddressRepository,
    private val caseOpeningPort: CaseOpeningPort,
    private val userService: UserService,
    private val antiCheat: AntiCheatProperties,
) {
    @GetMapping("/findings")
    fun findings(
        @RequestParam(required = false) status: CollusionFindingStatus?,
    ): List<CollusionFindingDto> = queryService.findings(status ?: CollusionFindingStatus.OPEN)

    @GetMapping("/findings/{findingId}/pair")
    fun pairDossier(
        @PathVariable findingId: Long,
    ): CollusionPairDossierDto = queryService.pairDossier(findingId)

    @GetMapping("/clusters/{clusterId}")
    fun cluster(
        @PathVariable clusterId: Long,
    ): AccountLinkClusterDto = queryService.cluster(clusterId)

    /**
     * Records that a human looked and said no.
     *
     * The detector honours this: a dismissed finding is not rewritten by the
     * next scan, so a judgement survives re-scoring.
     */
    @PostMapping("/findings/{findingId}/dismiss")
    @Transactional
    fun dismiss(
        authentication: Authentication,
        @PathVariable findingId: Long,
        @RequestBody request: CollusionReviewRequest,
    ): CollusionFindingDto {
        val admin = userService.getAuthenticatedUser(authentication)
        val finding = queryService.load(findingId)

        finding.status = CollusionFindingStatus.DISMISSED
        finding.reviewedBy = admin.id
        finding.reviewedAt = Date()
        finding.reviewNote = request.reason

        findingRepository.save(finding)

        return queryService.findings(CollusionFindingStatus.DISMISSED).first { it.id == findingId }
    }

    /**
     * Opens Tribunal cases for a win-trading finding.
     *
     * Both accounts are charged, because that is what `WIN_TRADING`'s own
     * sentencing promises. They become **two independent cases**: panels are
     * drawn separately and vote blind, so they can return different verdicts on
     * identical evidence. The shared finding id is what makes that visible.
     *
     * The evidence text is deliberately free of numbers — it is rendered
     * verbatim on public endpoints, and a rate or a threshold there tells a
     * cheater exactly what to stay under.
     */
    @PostMapping("/findings/{findingId}/open-cases")
    @Transactional
    fun openCases(
        authentication: Authentication,
        @PathVariable findingId: Long,
    ): CollusionCasesOpenedDto {
        // The one write here that the master switch stops. Reading findings,
        // dismissing them and overriding an address are all housekeeping a human
        // should still be able to do with the detector off — but this one turns
        // detector output into a public accusation with a panel and a lock
        // behind it, and the reason the switch gets flipped is usually that the
        // detector is not to be trusted right now. Explicit rather than a silent
        // no-op: an admin must not be left thinking they filed a case.
        if (!antiCheat.enabled) {
            throw ApiException(
                HttpStatus.CONFLICT,
                "The anti-cheat system is switched off; cases cannot be opened from its findings " +
                    "until anticheat.enabled is restored",
            )
        }

        val admin = userService.getAuthenticatedUser(authentication)
        val finding = queryService.load(findingId)

        if (finding.type != CollusionFindingType.WIN_TRADING_PAIR) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "Only win-trading findings open Tribunal cases; anything resting on account linkage " +
                    "cannot be argued in front of a panel that may not see the linkage",
            )
        }

        val accused = listOfNotNull(finding.nickname, finding.opponentNickname)

        if (accused.isEmpty()) {
            throw ApiException(HttpStatus.BAD_REQUEST, "This finding names no accounts")
        }

        val caseIds =
            accused.mapNotNull {
                caseOpeningPort.openWinTradingCase(
                    accusedNickname = it,
                    gameId = finding.gameId,
                    roundNumber = finding.roundNumber,
                    evidence = PUBLIC_EVIDENCE,
                    findingId = findingId,
                )
            }

        finding.status = CollusionFindingStatus.CASES_OPENED
        finding.reviewedBy = admin.id
        finding.reviewedAt = Date()

        findingRepository.save(finding)

        return CollusionCasesOpenedDto(
            findingId = findingId,
            caseIds = caseIds,
            note = "Each case is heard by its own panel, voting blind — the verdicts can differ",
        )
    }

    /** The infrastructure-address override, in both directions. */
    @PostMapping("/addresses/{addressId}/suppress")
    @Transactional
    fun suppress(
        @PathVariable addressId: Long,
        @RequestBody request: CollusionReviewRequest,
    ): SuppressionResult = setSuppressed(addressId, true, request.reason)

    @PostMapping("/addresses/{addressId}/unsuppress")
    @Transactional
    fun unsuppress(
        @PathVariable addressId: Long,
        @RequestBody request: CollusionReviewRequest,
    ): SuppressionResult = setSuppressed(addressId, false, request.reason)

    private fun setSuppressed(
        addressId: Long,
        suppressed: Boolean,
        note: String?,
    ): SuppressionResult {
        val address =
            addressRepository
                .findById(addressId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No address with id $addressId") }

        address.suppressed = suppressed
        // Setting a note is what marks the call as human — the scan checks for
        // it and stops recomputing `suppressed` from the degree afterwards.
        address.note = note ?: "Set manually"

        addressRepository.save(address)

        return SuppressionResult(addressId, suppressed, address.note)
    }

    data class SuppressionResult(
        val id: Long,
        val suppressed: Boolean,
        val note: String?,
    )

    private companion object {
        /**
         * No rate, no threshold, no window, no address. Rendered verbatim on
         * public endpoints; anything specific here is a tuning oracle.
         */
        private const val PUBLIC_EVIDENCE =
            "A review of this account's recent staked games against one specific opponent was " +
                "referred to the Tribunal. The technical breakdown is held by the platform."
    }
}
