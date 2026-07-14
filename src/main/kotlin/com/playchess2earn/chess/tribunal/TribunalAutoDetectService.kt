package com.playchess2earn.chess.tribunal

import org.springframework.stereotype.Service
import java.time.Instant
import java.util.Date
import kotlin.math.roundToInt


/**
 * Opens engine-assistance cases automatically. For each player active in a
 * recently-analyzed rated game, it averages their per-game analysis accuracy
 * over the last [TribunalAutoDetectProperties.windowGames] rated games and opens
 * a case when that average clears the threshold — a proxy for the mockup's
 * "engine match %". One open case per accused at a time (dedup).
 */
@Service
class TribunalAutoDetectService(
    private val tribunalCaseRepository: TribunalCaseRepository,
    private val tribunalService: TribunalService,
    private val props: TribunalAutoDetectProperties,
) {
    fun scan() {
        if (!props.enabled) return

        // A little wider than the scan interval so nothing slips through a gap.
        val since = Date.from(Instant.now().minus(props.checkRate.multipliedBy(2)))

        tribunalCaseRepository.findRecentlyAnalyzedRatedNicknames(since).forEach { nickname ->
            val accuracies = tribunalCaseRepository.findRecentRatedAccuracies(nickname, props.windowGames)

            if (accuracies.size < props.windowGames) return@forEach

            val average = accuracies.average()

            if (average < props.accuracyThreshold) return@forEach

            val hasOpenCase = tribunalCaseRepository.existsByAccusedNicknameAndTypeAndStatus(
                nickname, TribunalCaseType.ENGINE_ASSISTANCE, CaseStatus.OPEN,
            )

            if (hasOpenCase) return@forEach

            tribunalService.openEngineAssistanceCase(
                gameId = null,
                accusedNickname = nickname,
                evidence = "Average engine match ${average.roundToInt()}% across " +
                    "${accuracies.size} recent rated games",
                stake = null,
            )
        }
    }
}
