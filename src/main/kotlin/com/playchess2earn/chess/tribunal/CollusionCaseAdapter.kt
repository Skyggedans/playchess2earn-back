package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.collusion.CaseOpeningPort
import org.springframework.stereotype.Component

/**
 * Turns a reviewed collusion finding into a Tribunal case.
 *
 * Deduplicates on an already-open case of the same type for the same account,
 * exactly as the engine-assistance detector does: a second panel hearing the
 * same accusation splits attention rather than adding scrutiny.
 */
@Component
class CollusionCaseAdapter(
    private val tribunalService: TribunalService,
    private val tribunalCaseRepository: TribunalCaseRepository,
) : CaseOpeningPort {
    override fun openWinTradingCase(
        accusedNickname: String,
        gameId: String?,
        roundNumber: Int?,
        evidence: String,
        findingId: Long?,
    ): Long? {
        val hasOpenCase =
            tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatusAndAppealOfCaseIdIsNull(
                accusedNickname,
                TribunalCaseType.WIN_TRADING,
                CaseStatus.OPEN,
            )

        if (hasOpenCase) return null

        return tribunalService
            .openCollusionCase(
                type = TribunalCaseType.WIN_TRADING,
                gameId = gameId,
                roundNumber = roundNumber,
                accusedNickname = accusedNickname,
                evidence = evidence,
                findingId = findingId,
            ).id
    }
}
