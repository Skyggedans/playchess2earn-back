package com.playchess2earn.chess.bot

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import java.util.Date
import kotlin.random.Random

/**
 * Bots playing bots, so the Watch page is never empty (EG-882).
 *
 * Keeps [BotProperties.Showcase.classic] classic and
 * [BotProperties.Showcase.antichess] antichess boards running, two different
 * bots to a board, on a blitz or a rapid clock, and opens a new one at the
 * next check after one ends. The boards are ordinary bot games — free,
 * unrated, public — and show in the live lists with both seats flagged.
 */
@Service
class BotShowcaseService(
    private val properties: BotProperties,
    private val gameRepository: GameRepository,
    private val botAccounts: BotAccounts,
    private val lobbyService: LobbyService,
    private val random: Random,
) {
    @Autowired
    constructor(
        properties: BotProperties,
        gameRepository: GameRepository,
        botAccounts: BotAccounts,
        lobbyService: LobbyService,
    ) : this(properties, gameRepository, botAccounts, lobbyService, Random.Default)

    /** Opens what is missing; answers how many boards it opened. */
    fun topUp(): Int {
        if (!properties.enabled || !properties.showcase.enabled) return 0

        val openedSince = Date(System.currentTimeMillis() - BotGameService.OPENING_WINDOW.toMillis())
        val targets =
            mapOf(
                GameVariant.CLASSIC to properties.showcase.classic,
                GameVariant.ANTICHESS to properties.showcase.antichess,
            )

        return targets.entries.sumOf { (variant, target) ->
            val running = gameRepository.countLiveBotShowcases(variant.name, BotGameService.IN_PROGRESS, openedSince)
            val missing = (target - running).coerceAtLeast(0L).toInt()

            (1..missing).count { open(variant) }
        }
    }

    private fun open(variant: GameVariant): Boolean =
        runCatching {
            val (whiteLevel, blackLevel) = BotLevel.entries.shuffled(random).take(2)
            val white = botAccounts.account(whiteLevel)
            val black = botAccounts.account(blackLevel)
            val (time, increment) = CLOCKS.random(random)

            lobbyService.createBotPairing(
                white = white,
                black = black,
                creator = white,
                variant = variant,
                timeLimit = GameTimeLimit.LIMITED,
                timeMs = time,
                timeIncrementMs = increment,
            )
        }.onFailure { log.warn("Could not open a {} showcase board: {}", variant, it.message) }
            .isSuccess

    private companion object {
        private val log = LoggerFactory.getLogger(BotShowcaseService::class.java)

        /** Blitz 3+2 and rapid 5+3, in the milliseconds a lobby stores. */
        val CLOCKS = listOf(180_000 to 2_000, 300_000 to 3_000)
    }
}
