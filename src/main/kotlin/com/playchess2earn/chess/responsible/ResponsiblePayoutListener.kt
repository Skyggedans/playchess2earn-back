package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.event.SelfExclusionPayoutSettledEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * Records what `crypto` did with the balance a self-exclusion tried to return.
 *
 * The return half of [com.playchess2earn.chess.shared.event.SelfExclusionStartedEvent],
 * so the takeover panel can say what actually happened — sent, or held because
 * there is nowhere proven to send it — instead of promising a payout that never
 * left. Idempotent: events re-publish.
 */
@Component
class ResponsiblePayoutListener(
    private val responsibleBreakService: ResponsibleBreakService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @ApplicationModuleListener
    fun onSelfExclusionPayoutSettled(event: SelfExclusionPayoutSettledEvent) {
        val state = ResponsibleBreakPayoutState.entries.firstOrNull { it.name == event.state }

        if (state == null) {
            log.warn("Unknown self-exclusion payout state {} for break {}", event.state, event.breakId)

            return
        }

        responsibleBreakService.settlePayout(event.breakId, state, event.withdrawalId, event.amountUsd)
    }
}
