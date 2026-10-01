package com.playchess2earn.chess.game

import com.playchess2earn.chess.money.MoneyProperties
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * The configured values a game frame carries to its clients — the disconnect
 * grace window, the first-move window and the settlement rake.
 *
 * They live behind one game-module component rather than being read straight
 * from each properties bean, because the mapper that builds the frame can only
 * take collaborators by field injection (MapStruct owns its constructor), and a
 * cross-module bean must be depended on where the dependency is visible.
 */
@Component
class GameFrameSettings(
    private val moneyProperties: MoneyProperties,
    private val disconnectProperties: GameDisconnectProperties,
    // Defaulted so the fixture tests that build this by hand need not know
    // about it; Spring injects the bean, which is always there.
    private val firstMoveProperties: GameFirstMoveProperties = GameFirstMoveProperties(),
) {
    /** How long a disconnected player has before forfeiting; null when off. */
    val disconnectGraceSeconds: Long?
        get() = disconnectProperties.takeIf { it.enabled }?.grace?.seconds

    /** Each side's time for its first move of a round with a clock; null when off. */
    val firstMoveSeconds: Long?
        get() = firstMoveProperties.takeIf { it.enabled }?.timeout?.seconds

    /** The platform's cut of a decisive result, in basis points. */
    val settlementRakeBps: Int
        get() = moneyProperties.settlementRake.multiply(BigDecimal(BPS_SCALE)).toInt()

    companion object {
        /** A rate of 1 == 10 000 basis points. */
        private const val BPS_SCALE = 10_000
    }
}
