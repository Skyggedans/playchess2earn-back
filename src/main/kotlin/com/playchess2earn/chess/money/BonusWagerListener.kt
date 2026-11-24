package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.event.GameStakeSettledEvent
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * Feeds every settled staked round into the bonus wagering of both players
 * (EG-815).
 *
 * Each seat staked [GameStakeSettledEvent.stake], win, lose or draw: a draw
 * gives the stake back, but it was at risk for the whole round, which is what
 * wagering measures. With `money.enforce` off nothing was staked at all, so
 * nothing is counted.
 *
 * **No `@Transactional`.** `@ApplicationModuleListener` already implies
 * `REQUIRES_NEW`. A redelivery counts nothing twice: the round is recorded
 * once per player in `bonus_wagers`.
 */
@Component
class BonusWagerListener(
    private val bonusService: BonusService,
    private val moneyProperties: MoneyProperties,
) {
    @ApplicationModuleListener
    fun onStakeSettled(event: GameStakeSettledEvent) {
        if (!moneyProperties.enforce || event.stake <= BigDecimal.ZERO) return

        val reference = "${MoneyService.REF_LOBBY_GAME}:${event.lobbyGameId}#${event.roundNumber ?: 0}"

        listOf(event.whiteUserId, event.blackUserId)
            .distinct()
            .forEach { bonusService.recordWager(it, event.stake, reference) }
    }
}
