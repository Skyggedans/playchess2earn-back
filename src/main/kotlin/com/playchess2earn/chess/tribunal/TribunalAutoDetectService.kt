package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.FairPlayAssessment
import com.playchess2earn.chess.fairplay.FairPlayRiskService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.Date

/**
 * Opens engine-assistance cases from the fair-play detector's aggregate.
 *
 * It replaces a rule that averaged raw accuracy over four rated games and opened
 * a case above 92%. That rule is reachable by an honest 2200 who wins three short
 * games on blunders, because a raw average has no idea how many decisions it is
 * averaging over. What arrives here instead is a score that already refuses to
 * mix engine builds, discards each player's best game, and cannot be reached by
 * any single metric on its own.
 *
 * What this class does with it is unchanged and deliberately small: open a case.
 * Five moderators, four of five, and only then a penalty. Nothing automatic ever
 * touches an account.
 */
@Service
class TribunalAutoDetectService(
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val tribunalService: TribunalService,
    private val riskService: FairPlayRiskService,
    private val props: TribunalAutoDetectProperties,
    private val antiCheat: AntiCheatProperties,
) {
    fun scan() {
        // Checked here as well as in the schedule, and again inside
        // FairPlayRiskService. Opening a case is the most consequential thing
        // the automation does, so the switch is re-read at every layer that
        // could ever be called from somewhere new.
        if (!antiCheat.enabled || !props.enabled) return

        // A little wider than the scan interval so nothing slips through a gap.
        val since = Date.from(Instant.now().minus(props.checkRate.multipliedBy(2)))
        var opened = 0

        riskService.candidates(since).forEach { nickname ->
            if (opened >= props.maxCasesPerScan) return

            val assessment = riskService.assess(nickname) ?: return@forEach

            if (!assessment.qualifies) return@forEach
            if (hasOpenCase(nickname)) return@forEach
            if (isInReopenCooldown(nickname, assessment)) return@forEach

            // About the newest flagged round: a series holds several on one
            // game id, and the verdict refunds the one its case names (EG-489).
            tribunalService.openEngineAssistanceCase(
                gameId = assessment.gameIds.firstOrNull(),
                roundNumber = assessment.roundNumbers.firstOrNull(),
                accusedNickname = nickname,
                evidence = assessment.publicEvidence,
                stake = null,
            )

            opened += 1
        }
    }

    private fun hasOpenCase(nickname: String): Boolean =
        tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatusAndAppealOfCaseIdIsNull(
            nickname,
            TribunalCaseType.ENGINE_ASSISTANCE,
            CaseStatus.OPEN,
        )

    /**
     * Whether a recently acquitted player should be left alone.
     *
     * Without this, a NOT_GUILTY verdict buys nothing: the same games are still
     * the player's most recent ones, so the next scan six hours later re-accuses
     * them on identical evidence, and the one after that, forever. A panel's
     * decision has to mean something. Only a markedly worse picture than the one
     * they were cleared on reopens the question early.
     */
    private fun isInReopenCooldown(
        nickname: String,
        assessment: FairPlayAssessment,
    ): Boolean {
        val acquittal =
            tribunalCaseRepository.findFirstByAccusedNicknameAndTypeAndVerdictAndTimedOutFalseOrderByResolvedAtDesc(
                nickname,
                TribunalCaseType.ENGINE_ASSISTANCE,
                Verdict.NOT_GUILTY,
            ) ?: return false

        val resolvedAt = acquittal.resolvedAt?.toInstant() ?: return false

        if (resolvedAt.plus(props.reopenCooldown).isBefore(Instant.now())) return false

        return assessment.aggregateRisk < props.reopenRisk
    }
}
