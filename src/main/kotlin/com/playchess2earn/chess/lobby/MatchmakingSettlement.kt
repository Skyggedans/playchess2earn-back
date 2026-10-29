package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * The two moments in matchmaking where money moves: a pairing that both players
 * confirmed becomes a game, or a pairing that failed is unwound.
 *
 * Separate from [MatchmakingService] because both are transactional and both are
 * reached from more than one caller — a decline and the expiry sweep both unwind
 * — and a service that calls its own `@Transactional` method bypasses the proxy
 * unless it injects itself. Splitting the seam is cheaper than that indirection,
 * and it puts every ledger-touching line of the feature in one short file.
 *
 * Neither method notifies anybody. The caller owns the protocol; this owns the
 * state.
 */
@Service
class MatchmakingSettlement(
    private val queue: MatchmakingQueueService,
    private val store: MatchmakingStore,
    private val lobbyService: LobbyService,
    private val moneyService: MoneyService,
    private val properties: MatchmakingProperties,
    private val antiCheat: AntiCheatProperties,
    private val userRepository: UserRepository,
) {
    /**
     * Creates the game two confirmed players agreed on and moves both stakes onto
     * it. Returns the game id.
     *
     * One transaction on purpose: releasing the pairing escrow and re-taking it
     * against the lobby game are two halves of a single move, and a crash between
     * them would hand both players their stake back on a game that is about to
     * start.
     *
     * The terms are the pool's, so either seek's would do; each seat's screen
     * declaration is its own player's (GR-PRES-17), stored with the seat.
     */
    @Transactional
    fun start(pairing: MatchmakingPairing): String {
        val white = loadUser(pairing.white.userId)
        val black = loadUser(pairing.black.userId)
        val criteria = pairing.white.criteria

        val lobbyGame =
            lobbyService.createMatchmakingPairing(
                white = white,
                black = black,
                bet = criteria.bet,
                variant = criteria.variant,
                timeLimit = criteria.timeLimit,
                timeMs = criteria.time,
                timeIncrementMs = criteria.timeIncrement,
                recordable = criteria.recordable,
                whiteScreenCapable = pairing.white.criteria.screenCapable,
                blackScreenCapable = pairing.black.criteria.screenCapable,
            )

        // Whether the pairing escrow moved is immaterial: it is re-taken against the game right here.
        val _ = moneyService.cancelReserve(MoneyService.REF_MATCHMAKING, pairing.id)
        moneyService.reserve(white, lobbyGame.id, criteria.bet)
        moneyService.reserve(black, lobbyGame.id, criteria.bet)

        store.deletePairing(pairing)
        // These two have now played. Automatic pairing that can re-seat the same
        // accounts back to back turns a staked pool into a private channel for
        // moving money between them; a cooldown makes that cost real time per
        // board without anybody having to be caught first.
        if (antiCheat.enabled) {
            store.setRepeatCooldown(white.id!!, black.id!!, properties.repeatPairingCooldown)
        }
        recordWait(pairing)

        return lobbyGame.id
    }

    /**
     * Tears a pairing down: refund whatever was escrowed, keep the pair apart for
     * a while, and put both seekers back in their pool.
     *
     * Both go back to searching rather than out of the flow entirely — a decline
     * says "not this opponent", not "not a game".
     */
    @Transactional
    fun unwind(pairing: MatchmakingPairing) {
        // Nothing here reports a balance, so whether the escrow moved is not needed.
        val _ = moneyService.cancelReserve(MoneyService.REF_MATCHMAKING, pairing.id)

        store.deletePairing(pairing)
        store.setCooldown(pairing.white.userId, pairing.black.userId, properties.declineCooldown)

        listOf(pairing.white, pairing.black).forEach { seek ->
            store.saveSeek(seek, properties.seekTtl)
            queue.reopen(seek.criteria.pool, seek.id, seek.rating)
        }
    }

    /**
     * Feeds the "avg wait" figure. The pairing's wait is the shorter of the two —
     * the arrival typically waited no time at all, and quoting the opener's wait
     * would tell a newcomer to expect a queue they will not join.
     */
    private fun recordWait(pairing: MatchmakingPairing) {
        val now = Instant.now().toEpochMilli()
        val waited = listOf(pairing.white, pairing.black).minOf { now - it.queuedAtEpochMs }

        queue.recordWait(
            pool = pairing.white.criteria.pool,
            seconds = (waited / 1000).coerceAtLeast(0),
            samples = properties.waitSamples,
        )
    }

    private fun loadUser(userId: Long): User =
        userRepository.findById(userId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User $userId not found")
        }
}
