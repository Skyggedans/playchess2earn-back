package com.playchess2earn.chess.game

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.game.dto.GameRoundDto
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyMapper
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.lobby.isRated
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.SettlementSummary
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.shared.config.AsyncConfig
import com.playchess2earn.chess.shared.event.CreateLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.DeleteLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.shared.event.GameConcludedEvent
import com.playchess2earn.chess.shared.event.GameStakeSettledEvent
import com.playchess2earn.chess.shared.event.LobbyGameReadyToStartEvent
import com.playchess2earn.chess.shared.event.StartRecordingEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.event.StopRecordingEvent
import com.playchess2earn.chess.shared.event.YourMoveEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.shared.redis.incrementInWindow
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.isBot
import com.playchess2earn.scalachesswrapper.LichessGame
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import jakarta.persistence.OptimisticLockException
import jakarta.persistence.PersistenceContext
import jakarta.persistence.PersistenceException
import jakarta.persistence.PessimisticLockException
import org.hibernate.exception.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.CachePut
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.scheduling.annotation.Async
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * A move clock's payload in Redis: the side on move and when its time runs
 * out. Written by [GameClockIndex] beside the deadline index, in the bytes the
 * cache always wrote; the sweep judges by the saved game, not by this (EG-518).
 */
@JsonTypeName("GameTimers")
data class GameTimers(
    @param:JsonProperty("side")
    val side: GameSide,
    @param:JsonProperty("expiration")
    val expiration: Long,
)

enum class AbandonOutcome { ABANDONED, SKIPPED }

data class AbandonSummary(
    val abandoned: Int,
    val skipped: Int,
    val failed: Int,
)

@Service
class GameService(
    private val cacheManager: CacheManager,
    @PersistenceContext private val entityManager: EntityManager,
    private val gameMapper: GameMapper,
    private val gameMoveMapper: GameMoveMapper,
    private val gameRepository: GameRepository,
    private val gamePresenceService: GamePresenceService,
    private val gameRoundRepository: GameRoundRepository,
    private val lichessMapper: LichessMapper,
    private val eventPublisher: ApplicationEventPublisher,
    private val lobbyMapper: LobbyMapper,
    private val moneyService: MoneyService,
    private val maintenanceState: MaintenanceStatePort,
    private val ratingService: RatingService,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val runningGamesService: RunningGamesService,
    private val userService: UserService,
    @param:Lazy private val lobbyService: LobbyService,
    @param:Lazy private val self: GameService,
    private val lobbyRepository: LobbyRepository,
    private val reputationPort: ReputationPort,
    private val referralPort: ReferralPort,
    private val trophyPort: TrophyPort,
    private val gameLimits: GameLimitsProperties,
    private val antiCheat: AntiCheatProperties,
    private val tournamentPort: TournamentPort,
    // Defaulted so the tests that build this service by hand need not know
    // about it; Spring injects the bean when there is one, which is always.
    private val timeoutMetrics: GameTimeoutMetrics = GameTimeoutMetrics(SimpleMeterRegistry(), GameTimeoutProperties()),
    // The same, and for the same reason.
    private val firstMove: GameFirstMoveProperties = GameFirstMoveProperties(),
    // What a move reads as "now". A test sets it, so a clock can run out
    // exactly at the moment the move arrives.
    private val now: () -> Long = System::currentTimeMillis,
    // The move clocks in Redis (EG-518). Defaulted on the template, so the
    // tests that build this service by hand get one that writes through it.
    private val clockIndex: GameClockIndex = GameClockIndex(redisTemplate),
    // Boards found out of step with the saved game (EG-542). Defaulted for
    // the same reason as the timeout metrics.
    private val boardMetrics: GameBoardMetrics = GameBoardMetrics(SimpleMeterRegistry()),
    // The capture lapses of Full games (GR-PRES-17). Defaulted on the template
    // as the clocks are, so a hand-built service clears them through it.
    private val captureLapses: GameCaptureLapses = GameCaptureLapses(redisTemplate),
    private val capture: GameCaptureProperties = GameCaptureProperties(),
    // The last look at a Full game's room. Defaulted to a look that cannot
    // read it, so a hand-built service never forfeits for capture; Spring
    // injects the livekit adapter once there is one.
    private val captureLook: CaptureLookPort = CaptureLookPort.UNREADABLE,
) {
    private val log = LoggerFactory.getLogger(GameService::class.java)

    private val inProgressStatuses = GameStatus.entries.filter { it.isInProgress }

    /** Where a move clock may run: under way, past START (GR-CLOCK-01). */
    private val clockStatuses = inProgressStatuses - GameStatus.START

    @JsonTypeName("LichessCacheEntry")
    data class LichessCacheEntry(
        val variant: String,
        val sans: List<String>,
    )

    /**
     * On a pool of its own (EG-525), not the shared one the other module
     * listeners use: an arena's opening starts a game for every board at
     * once, and on the shared pool the starts beyond its room were refused,
     * leaving boards with no game. The `@Async` here outranks the one inside
     * `@ApplicationModuleListener`, which names no pool.
     */
    @Async(AsyncConfig.GAME_START_EXECUTOR)
    @ApplicationModuleListener
    fun onLobbyGameReadyToStart(event: LobbyGameReadyToStartEvent) {
        createGameForLobby(event.lobbyGameId)
    }

    /**
     * Creates the lobby's game, once, and only while the lobby still waits for
     * it.
     *
     * A ready event can come round again, minutes late: resubmitted after its
     * listener failed, or after the replica running it stopped between the
     * listener's commit and Modulith marking it complete (EG-510). Creating
     * the game a second time failed on `games_pkey` at every resubmission
     * (EG-460). By then the lobby may have its game, or be no accepted lobby
     * at all, and such an event completes with no effect and a WARN (the
     * owner's decision, 2026-10-09) instead of failing until it is dead.
     *
     * An accepted lobby with no game still waits for one: its stakes are in
     * escrow, and only a game settles or voids them, however late it comes.
     */
    private fun createGameForLobby(lobbyGameId: String) {
        if (gameRepository.existsById(lobbyGameId)) {
            log.warn("Game {} already exists; its ready event was delivered again and starts nothing", lobbyGameId)

            return
        }

        val lobby = lobbyRepository.findById(lobbyGameId).orElse(null)

        if (lobby == null) {
            log.warn("Lobby game {} is gone; its ready event starts nothing", lobbyGameId)

            return
        }

        if (lobby.status != LobbyGameStatus.ACCEPTED) {
            log.warn("Lobby game {} is {}, not ACCEPTED; its ready event starts nothing", lobbyGameId, lobby.status)

            return
        }

        createGame(lobby)
    }

    /**
     * Judges a clock the index found due -- by the saved game, never by Redis
     * (EG-518). The index only says when to look: its entry, and the payload
     * beside it, can be the previous move's (a replica that died between the
     * commit and Redis) or ahead of the saved clock, and judged by them the
     * sweep timed out the player who had just moved, from a clock that move
     * had reset. The side on move, the time stored on the last ply and when it
     * was made decide, with the arithmetic the frames and a late move use
     * ([clockDeadline], [clockLeft]): not out of time, the clock is armed again
     * as saved and nothing is settled; out of time, the side the saved game
     * has on move loses.
     */
    @Transactional
    fun checkGameTimers(gameId: String) {
        // Multi-instance safety: the timer scan (GameSchedule) runs on every
        // node, so without coordination an expired game would be processed once
        // per node — double scoring/payout, unacceptable for a money game. Claim
        // the game with a short-lived Redis lock so only one caller transitions
        // it. The claim goes through redisTemplate (immediate) rather than the
        // transaction-aware cacheManager (whose eviction is deferred to commit,
        // leaving the scanned key visible during processing). A committed
        // attempt keeps the lock: it TTLs out, covering the window until the
        // post-commit eviction removes the timer key. An attempt that rolled
        // back lets it go at once, so the next tick on any node retries.
        val claim = "$TIMER_CHECK_LOCK::$gameId"
        val claimed =
            redisTemplate
                .opsForValue()
                .setIfAbsent(claim, "1", Duration.ofSeconds(TIMER_CLAIM_TTL_SECONDS))
        if (claimed != true) return

        releaseUnlessCommitted(claim)

        // A deadline whose game is not there at all (a database reset under a
        // live Redis) is dropped, or it would be claimed every tick for good.
        val loaded =
            gameRepository.findById(gameId).orElse(null) ?: run {
                evictGameTimersFromCache(gameId)
                redisTemplate.opsForZSet().remove(TIMER_DEADLINES, gameId)

                return
            }

        // Defense-in-depth: the game may have ended (resign/draw/rematch) between
        // the scan and the claim — never overwrite a finished game with a TIMEOUT.
        // And drop the deadline while here: cleanUp normally does, but one that
        // survived it would be re-claimed every tick, and applied the moment a
        // rematch put the game back in progress — timing round 2 out before
        // anyone had moved.
        //
        // START too: no clock runs before both sides have moved (GR-CLOCK-01),
        // so a deadline on a START board is always the last round's — a move
        // writes its timer after its own commit, and a resignation committed in
        // between leaves it alive on the finished board. On a staked series it
        // would pay out the new round's escrow for a round nobody played.
        if (!loaded.status.isInProgress || loaded.status == GameStatus.START) {
            evictGameTimersFromCache(gameId)
            redisTemplate.opsForZSet().remove(TIMER_DEADLINES, gameId)

            return
        }

        val onMove = loaded.currentSide
        val deadline = onMove?.let { clockDeadline(loaded, it) }

        // No clock runs on the saved game -- taken back to before both sides
        // had moved, say: whatever Redis had is disarmed, as of this version.
        if (onMove == null || deadline == null) {
            armClock(loaded)
            redisTemplate.delete(claim)

            return
        }

        // The wall stops the clock (EG-505): nobody can move behind it, so the
        // time it was up, and the resume grace after it, is left out -- read
        // from the recorded windows, so a replica that has not noticed the
        // wall yet settles nothing either. Not out of time yet: arm the clock
        // as saved, looked at the moment it would run out, and let the claim
        // go, or a flag falling inside its TTL would wait that long.
        val now = now()
        val lastMoveAt = loaded.lastMove!!.time
        val dueAt = deadline + maintenanceState.frozenMs(lastMoveAt, now)

        if (dueAt > now) {
            armClock(loaded, sweepAt = dueAt)
            redisTemplate.delete(claim)

            return
        }

        // What the metric is told, read now: cleanUp() below clears the game's
        // presence, and the loser's clock is the one on the last ply — which a
        // player who never moved never spent.
        val timeout =
            GameTimeout(
                gameId = gameId,
                roundNumber = loaded.currentRoundNumber,
                loserSide = onMove,
                loserClockMs = clockOf(loaded, onMove),
                silentMs = now - lastMoveAt,
                isLoserConnected = onMove !in gamePresenceService.offlineDeadlines(gameId).keys,
            )

        val settled = settleTimeout(loaded, onMove, timeout)

        publishGameState(gameMapper.mapToStompShortDto(settled.gameDto))
        runningGamesService.refreshAfterCommit(settled.game)
    }

    /**
     * Settles the round as lost on time by [loser], in the caller's
     * transaction: the sweep's, once a deadline has passed, or a move's that
     * came after the flag (EG-516). Both settle it the same way, so a flag
     * ends the round alike whichever finds it first; the row's version lets
     * one of them commit.
     *
     * Against a side that cannot mate the flag is a draw (EG-533, FIDE 6.9):
     * no winner, so both stakes come back and the rating scores it half a
     * point each, and the series score counts it for nobody. The flag still
     * fell -- the clock reads 0 and the timeout is counted -- and nobody chose
     * the draw, so [Game.concludedBy] stays null.
     */
    private fun settleTimeout(
        loaded: Game,
        loser: GameSide,
        timeout: GameTimeout,
    ): SettledTimeout {
        val drawn = standingSideCannotMate(loaded, loser)
        val game =
            loaded
                .copy(
                    currentSide = null,
                    winnerSide = if (drawn) null else loser.negate(),
                    status = if (drawn) GameStatus.DRAW else GameStatus.TIMEOUT,
                    conclusionReason =
                        if (drawn) GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL else GameConclusionReason.TIMEOUT,
                ).let {
                    if (loser == GameSide.WHITE) {
                        it.copy(
                            whitePlayerTime = 0,
                        )
                    } else {
                        it.copy(
                            blackPlayerTime = 0,
                        )
                    }
                }.let {
                    settleRating(it)
                }

        cleanUp(game)

        val gameDto = self.saveGame(game)

        // Once the timeout is on record: a save that fails is retried by the
        // next tick, and must not have been counted already.
        timeoutMetrics.record(timeout)

        return SettledTimeout(game, gameDto)
    }

    /**
     * Whether the side whose flag stands, [loser]'s opponent, cannot mate by
     * any series of legal moves on the saved game's board -- scalachess's
     * answer for the variant, as lichess gives it (EG-533, owner decision 2):
     * a lone king; in standard chess and Chess960 also a knight against
     * queens only, or bishops against no knight, no pawn and no bishop on the
     * other colour; never in crazyhouse, King of the Hill or Racing Kings.
     *
     * The wrapper's `isInsufficientMaterial` is scalachess's
     * `opponentHasInsufficientMaterial`, its timeout predicate: it asks about
     * the side NOT to move. Every flag is judged with the flagged side on move
     * -- the sweep's and a command's loser is the row's side to move, a late
     * move's is the mover -- so it is asked about the side whose flag stands.
     * A board with the other side on move would answer the wrong question,
     * and is judged by the old rule.
     *
     * The board is the saved rows', a Chess960 round's from its recorded
     * start, as a move's is (GR-INTER-20); the cache is never asked. A board
     * that does not replay is counted ([refuseUnreplayable]) and judged by
     * the old rule too: refusing would leave the flag unsettled on every tick.
     */
    private fun standingSideCannotMate(
        game: Game,
        loser: GameSide,
    ): Boolean {
        val board =
            try {
                boardAfter(game, game.moves.sortedBy { it.number })
            } catch (e: GameException) {
                log.warn("Game {} round {}: no board to judge {}'s flag on: {}", game.id, game.currentRoundNumber, loser, e.message)

                return false
            }

        val onMove = lichessMapper.mapToGameSide(board.currentColor)

        if (onMove != loser) {
            log.warn("Game {} round {}: {} is on move on the board, so {}'s flag loses", game.id, game.currentRoundNumber, onMove, loser)

            return false
        }

        return board.isInsufficientMaterial
    }

    /** A round [settleTimeout] ended, and the frame its save produced. */
    private data class SettledTimeout(
        val game: Game,
        val gameDto: StompGameDto,
    )

    /**
     * Lets the claim at [key] go when the surrounding transaction ends in
     * anything but a commit (EG-516). Held for its TTL, the claim of a sweep
     * that rolled back -- a move or an offer committed first, the money or
     * Redis failed -- left the flag unjudged on every node. A committed claim
     * stays: it covers the moment until the post-commit eviction removes the
     * timer it settled. Outside a transaction there is no end to wait for.
     */
    private fun releaseUnlessCommitted(key: String) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status != TransactionSynchronization.STATUS_COMMITTED) {
                        redisTemplate.delete(key)
                    }
                }
            },
        )
    }

    /**
     * Settles a win by abandonment on demand, for the player still at the board.
     *
     * The scheduled sweep gets there on its own within the second, so this only
     * ever brings that moment forward — every rule is re-checked by
     * [checkDisconnectDeadline] under its own claim, and a game already settled
     * (by the sweep or another node) is left alone. It exists so the waiting
     * player has a way to act, and as a way out if a sweep ever misses a game.
     */
    fun claimDisconnectForfeit(
        authentication: Authentication,
        gameId: String,
    ) {
        val user = userService.getAuthenticatedUser(authentication)
        val game = loadGame(gameId)

        // Not checkAccess(): its GameException carries a STOMP error code and no
        // HTTP status, so over REST it surfaces as a 500 — which the client
        // reads as a broken session rather than "this isn't your game".
        if (user.nickname != game.whitePlayerNickname && user.nickname != game.blackPlayerNickname) {
            throw ApiException(HttpStatus.FORBIDDEN, "User is not in the game")
        }

        self.checkDisconnectDeadline(gameId)
    }

    /**
     * Settles a game against a player who stayed disconnected past their grace
     * window ([GameDisconnectProperties]). Counts exactly as a loss — winner,
     * score, rating and money all settle the same way a timeout does — because
     * that is what it is: the disconnected player stopped playing.
     *
     * Same multi-instance discipline as [checkGameTimers]: a short-lived Redis
     * claim so only one node transitions the game, and a last look at the
     * player's sessions under the claim so a player who reconnected in the
     * meantime is not forfeited by a stale window.
     */
    @Transactional
    fun checkDisconnectDeadline(gameId: String) {
        val now = System.currentTimeMillis()
        val offline = gamePresenceService.offlineDeadlines(gameId)

        if (offline.isEmpty()) {
            // Everyone is back: an orphaned scan entry, drop it.
            gamePresenceService.clear(gameId)

            return
        }

        // A window the wall put back (EG-505) is not due where the index said:
        // sweep it again when it is.
        val due =
            offline.filterValues { it <= now }.minByOrNull { it.value } ?: run {
                gamePresenceService.sweepAgainAt(gameId, offline.values.min())

                return
            }

        // Released on rollback and short, as the timer sweep's is (EG-504): a
        // forfeit that rolled back, or a replica that died holding the claim,
        // must not put the forfeit off on every replica.
        val claim = "$DISCONNECT_CHECK_LOCK::$gameId"
        val claimed =
            redisTemplate
                .opsForValue()
                .setIfAbsent(claim, "1", Duration.ofSeconds(TIMER_CLAIM_TTL_SECONDS))
        if (claimed != true) return

        releaseUnlessCommitted(claim)

        val loaded = loadGame(gameId)

        if (!loaded.status.isInProgress) {
            gamePresenceService.clear(gameId)

            return
        }

        val offlineSide = due.key

        // The last look, under the claim (EG-504): a player connected again
        // keeps the game, whatever armed the window -- a "came online" lost
        // in a race, or a window armed while another session still held them.
        // The claim goes too, or the other side's window, if due, would wait
        // out its TTL.
        if (gamePresenceService.cameBack(loaded, offlineSide)) {
            redisTemplate.delete(claim)

            return
        }

        // Gone before both sides had moved: nothing was played, so there is no
        // game to lose. The round is voided against them, as a first move never
        // made is (EG-492), and an arena board scores them the pairing, unrated.
        if (loaded.moves.size < 2) {
            log.info("Game {} settled against {} — offline past the grace window before the first moves", gameId, offlineSide)

            settleBeforeFirstMoves(loaded, offlineSide, GameConclusionReason.DISCONNECT)

            return
        }

        val winner = offlineSide.negate()

        log.info("Game {} forfeited by {} — offline past the grace window", gameId, offlineSide)

        val game =
            loaded
                .copy(
                    currentSide = null,
                    winnerSide = winner,
                    status = GameStatus.FORFEIT,
                    conclusionReason = GameConclusionReason.DISCONNECT,
                ).let {
                    settleRating(it)
                }

        cleanUp(game)

        val gameDto = self.saveGame(game)

        publishGameState(gameMapper.mapToStompShortDto(gameDto))
        runningGamesService.refreshAfterCommit(game)
    }

    /**
     * Settles a Full game against a player whose required capture stayed down
     * past its lapse (GR-PRES-17, EG-639): a forfeit to the opponent, settled
     * as a disconnect's is. Before both sides have moved the round is voided
     * against them instead (GR-PRES-11); with both seats down when the first
     * lapse falls due it is voided against nobody, as a platform fault.
     *
     * Nobody is blamed for what is not theirs. Every one of these stands the
     * lapse down, tells the table and lets the claim go, settling nothing: a
     * disconnect window on the seat (it governs), the maintenance wall up while
     * the lapse ran, a room the last look cannot read or a round not being
     * recorded (every lapse of the game), and a capture back by the last look.
     * The monitor arms a lapse again if the capture is still down afterwards.
     *
     * The locks, in order. The Redis claim first, as the disconnect sweep
     * takes it. Every stand-down branch after it holds no database lock, and
     * the last look at the room -- a LiveKit call bounded by that client's own
     * timeout -- is taken there, before any row is locked. Only then are the
     * users rows locked (by the rating settlement, [settleBeforeFirstMoves] or
     * [lockPlayers]), money moves next, and the save comes last and is checked
     * against the row's version: a move that commits in between makes it fail,
     * and the next tick judges the game again.
     */
    @Transactional
    fun checkCaptureDeadline(gameId: String) {
        // The master switch: nothing arms and nothing forfeits while it is off.
        if (!antiCheat.enabled) {
            captureLapses.clear(gameId)

            return
        }

        val now = now()
        val lapses = captureLapses.deadlines(gameId)

        if (lapses.isEmpty()) {
            // Stood down since the index was read: an orphaned entry, drop it.
            captureLapses.clear(gameId)

            return
        }

        val due =
            lapses.filterValues { it <= now }.minByOrNull { it.value } ?: run {
                captureLapses.sweepAgainAt(gameId, lapses.values.min())

                return
            }

        // The disconnect sweep's claim discipline (EG-504): short, and let go
        // on a rollback, so a forfeit that failed is retried at the next tick.
        val claim = "$CAPTURE_CHECK_LOCK::$gameId"
        val claimed =
            redisTemplate
                .opsForValue()
                .setIfAbsent(claim, "1", Duration.ofSeconds(TIMER_CLAIM_TTL_SECONDS))
        if (claimed != true) return

        releaseUnlessCommitted(claim)

        val loaded = loadGame(gameId)

        // Ended meanwhile: a lapse is the round's, and that round is over. The
        // disconnect bookkeeping is not this sweep's to drop.
        if (!loaded.status.isInProgress) {
            captureLapses.clear(gameId)

            return
        }

        val (side, deadline) = due

        if (side in gamePresenceService.offlineDeadlines(gameId)) {
            log.info("Capture lapse of {} in game {} gives way to the disconnect window", side, gameId)

            standCaptureDown(gameId, claim, side)

            return
        }

        val lapsedFrom = Instant.ofEpochMilli(deadline - capture.lapse.toMillis())

        if (maintenanceState.wasDownBetween(lapsedFrom, Instant.ofEpochMilli(now))) {
            log.info("Capture lapse of {} in game {} ran behind the maintenance wall; it stands down", side, gameId)

            standCaptureDown(gameId, claim, side)

            return
        }

        val lapsed = loaded.captureBoard()?.let { captureLook.lapsedSides(it) }

        if (lapsed == null) {
            log.info("Game {} cannot be judged for capture at the last look; every lapse stands down", gameId)

            standCaptureDown(gameId, claim)

            return
        }

        if (side !in lapsed) {
            log.info("Capture of {} in game {} is back by the last look", side, gameId)

            standCaptureDown(gameId, claim, side)

            return
        }

        if (lapses.keys.containsAll(GameSide.entries) && lapsed.containsAll(GameSide.entries)) {
            log.info("Game {} voided: both seats' capture down when the first lapse fell due", gameId)

            voidForThePlatform(loaded)

            return
        }

        if (loaded.moves.size < 2) {
            log.info("Game {} settled against {} — capture down past its lapse before the first moves", gameId, side)

            settleBeforeFirstMoves(loaded, side, GameConclusionReason.CAPTURE_LOST)

            return
        }

        log.info("Game {} forfeited by {} — capture down past its lapse", gameId, side)

        val game =
            loaded
                .copy(
                    currentSide = null,
                    winnerSide = side.negate(),
                    status = GameStatus.FORFEIT,
                    conclusionReason = GameConclusionReason.CAPTURE_LOST,
                ).let {
                    settleRating(it)
                }

        cleanUp(game)

        val gameDto = self.saveGame(game)

        publishGameState(gameMapper.mapToStompShortDto(gameDto))
        runningGamesService.refreshAfterCommit(game)
    }

    /**
     * Stands [side]'s capture lapse in [gameId] down, or every lapse there
     * when [side] is null, tells the table, and lets [claim] go: a lapse the
     * other seat still runs is then judged at its own deadline, not after the
     * claim's TTL.
     */
    private fun standCaptureDown(
        gameId: String,
        claim: String,
        side: GameSide? = null,
    ) {
        if (side == null) {
            captureLapses.clear(gameId)
        } else {
            captureLapses.disarm(gameId, side)
        }

        gamePresenceService.publishQuietly(gameId)
        redisTemplate.delete(claim)
    }

    /**
     * Settles a round whose first move did not come in time (EG-492).
     *
     * Each side of a round with a clock has [GameFirstMoveProperties.timeout]
     * for its first move. No clock runs before black's, so nothing else ever
     * ended a round that a connected player simply did not play: the stakes
     * sat in escrow for a day, and the only way out was an abort that charged
     * the player who had been waiting. The round is voided now -- both stakes
     * back, nothing rated, nothing scored -- and the cancel penalty and the
     * reputation hit are the no-show's alone. On an arena board they lose the
     * pairing instead.
     *
     * The deadline on the row decides, not the index entry the sweep found: a
     * move or a takeback may have moved it since. Same claim discipline as
     * [checkGameTimers]; a move that commits first wins, because the void's
     * save is then refused on the row's version.
     */
    @Transactional
    fun checkFirstMoveDeadline(gameId: String) {
        val game = loadGame(gameId)
        val deadline = game.firstMoveDeadline

        if (deadline == null || !awaitsFirstMove(game)) {
            // Left behind: both sides have moved, or the round is over.
            redisTemplate.opsForZSet().remove(FIRST_MOVE_DEADLINES, gameId)

            return
        }

        // Moved later since the sweep read the index; the save that moved it
        // indexed the new one, which is what brings the sweep back.
        if (deadline.time > System.currentTimeMillis()) return

        // The window stands still behind the wall, as the clocks do (EG-505):
        // what was left of it when the wall went up runs after the wall.
        val now = System.currentTimeMillis()
        val dueAt = deadline.time + maintenanceState.frozenMs(deadline.time - firstMove.timeout.toMillis(), now)

        if (dueAt > now) {
            redisTemplate.opsForZSet().add(FIRST_MOVE_DEADLINES, gameId, dueAt.toDouble())

            return
        }

        // The same claim discipline as the disconnect sweep's (EG-504).
        val claim = "$FIRST_MOVE_CHECK_LOCK::$gameId"
        val claimed =
            redisTemplate
                .opsForValue()
                .setIfAbsent(claim, "1", Duration.ofSeconds(TIMER_CLAIM_TTL_SECONDS))
        if (claimed != true) return

        releaseUnlessCommitted(claim)

        // White has not moved, or white has and black has not.
        val noShow = if (game.moves.isEmpty()) GameSide.WHITE else GameSide.BLACK

        log.info("Game {} round {}: {} did not make their first move in time", gameId, game.currentRoundNumber, noShow)

        settleBeforeFirstMoves(game, noShow, GameConclusionReason.NO_FIRST_MOVE)
    }

    /**
     * Ends a round that never got going because of one player (EG-492): a first
     * move not made, or a player gone before both sides had moved. Nothing was
     * played, so nothing is rated or scored as chess: the round is voided
     * against them -- on an arena board they lose the pairing instead -- and the
     * reputation hit is theirs.
     *
     * A window that ran behind the maintenance wall stood still while it was up
     * (EG-505), so a deadline missed after it is the player's own, as any other.
     */
    private fun settleBeforeFirstMoves(
        game: Game,
        absent: GameSide,
        reason: GameConclusionReason,
    ) {
        // Both stakes move before the absent player's users row is written; a
        // rating settlement locks that row before it moves money (EG-508).
        lockPlayers(game)

        val settled =
            if (game.lobby.type == GameType.TOURNAMENT) {
                forfeitPairing(game, absent, reason)
            } else {
                voidAgainst(game, absent, reason)
            }

        val gameDto = self.saveGame(settled)

        publishGameState(gameMapper.mapToStompShortDto(gameDto))
        runningGamesService.refreshAfterCommit(settled)

        nicknameOf(game, absent)?.let { reputationPort.recordLeftGame(it, game.id) }
    }

    /**
     * Voids the round against the player who was not there: both stakes back,
     * and the cancel penalty is theirs. [cancelGame] charges the player who
     * chose to abort; here nobody chose, and the player who was waiting must
     * not pay for it. Names the player, since a void has no winner to say
     * whose it was.
     */
    private fun voidAgainst(
        game: Game,
        absent: GameSide,
        reason: GameConclusionReason,
    ): Game {
        cleanUp(game)

        // Refund before the penalty, as cancelGame does: until the escrow is
        // released the stake is not available, and the penalty is charged from
        // what is.
        val refunded = moneyService.cancelReserve(game.lobby.id)

        when (absent) {
            GameSide.WHITE -> game.lobby.whitePlayer
            GameSide.BLACK -> game.lobby.blackPlayer
        }?.let { moneyService.chargeCancelPenalty(it, game.lobby.id) }

        return stampRefund(
            game.copy(
                status = GameStatus.CANCEL,
                conclusionReason = reason,
                concludedBy = nicknameOf(game, absent),
            ),
            refunded,
        )
    }

    /**
     * Voids the round with nobody to blame: both seats' required capture was
     * down when the first lapse fell due, which is presumed the platform's
     * fault (GR-PRES-17). Both stakes back, and no penalty, no reputation entry
     * and nobody named, as a stale game voided by an outage (GR-PRES-07).
     *
     * The users rows are locked before the escrow is released, the order a
     * rating settlement of either player takes (EG-508).
     */
    private fun voidForThePlatform(game: Game) {
        lockPlayers(game)
        cleanUp(game)

        val refunded = moneyService.cancelReserve(game.lobby.id)
        val voided =
            stampRefund(
                game.copy(
                    status = GameStatus.CANCEL,
                    conclusionReason = GameConclusionReason.CAPTURE_LOST,
                    concludedBy = null,
                ),
                refunded,
            )
        val gameDto = self.saveGame(voided)

        publishGameState(gameMapper.mapToStompShortDto(gameDto))
        runningGamesService.refreshAfterCommit(voided)
    }

    /**
     * An arena pairing lost by the player who was not there. The arena scores
     * it; a void would hand them a fresh pairing and cost the player who came
     * theirs. Unrated, though a played arena game is rated (GR-SCORE-07):
     * nothing was played. An arena board stakes nothing of its own -- the
     * tournament holds the pot -- so there is no penalty to charge either.
     */
    private fun forfeitPairing(
        game: Game,
        absent: GameSide,
        reason: GameConclusionReason,
    ): Game {
        val winner = absent.negate()
        val lost =
            game.copy(
                currentSide = null,
                winnerSide = winner,
                status = GameStatus.FORFEIT,
                conclusionReason = reason,
            )

        cleanUp(lost)

        return lost
    }

    private fun nicknameOf(
        game: Game,
        side: GameSide,
    ): String? = if (side == GameSide.WHITE) game.whitePlayerNickname else game.blackPlayerNickname

    /**
     * Whether a first move is due on [game]: a round with a clock, under way,
     * before both sides have moved -- the window GR-INTER-15 calls "before the
     * first moves", takebacks included.
     */
    private fun awaitsFirstMove(game: Game): Boolean =
        firstMove.enabled &&
            game.lobby.timeLimit == GameTimeLimit.LIMITED &&
            game.status.isInProgress &&
            game.moves.size < 2

    /** When a first move falling due at [now] must be made by; null on a board without a clock. */
    private fun firstMoveDeadlineFrom(
        lobby: LobbyGame,
        now: Long,
    ): Date? =
        if (firstMove.enabled && lobby.timeLimit == GameTimeLimit.LIMITED) {
            Date(now + firstMove.timeout.toMillis())
        } else {
            null
        }

    /**
     * Puts the clock index back in step with the saved games (EG-518): every
     * board whose move clock runs, and whose entry in Redis is missing or was
     * written from an older version, is armed again from its saved row. That
     * is a write lost to a replica that died between its commit and Redis, one
     * that failed, one the previous build made, or an entry something removed
     * since.
     *
     * At boot and every few seconds, on every replica. It used to be a boot
     * migration indexing every payload it found, over whatever entry was
     * there: in a rolling deploy, over the one a move had just written on the
     * other replica. The versions keep a write here from undoing a newer one,
     * and a current entry is not touched at all -- not even read from the
     * database.
     */
    fun reconcileClocks() {
        val running = gameRepository.findClockVersions(GameTimeLimit.LIMITED, clockStatuses)

        if (running.isEmpty()) return

        val stale = clockIndex.stale(running.associate { it.id to it.version })

        stale.forEach { gameId -> gameRepository.findById(gameId).ifPresent { armClock(it) } }

        if (stale.isNotEmpty()) {
            log.info("Clock index: armed {} of {} running clocks again from their saved games", stale.size, running.size)
        }
    }

    fun createGame(lobby: LobbyGame) {
        val whitePlayerUser = lobby.whitePlayer
        val blackPlayerUser = lobby.blackPlayer

        if (whitePlayerUser == null || blackPlayerUser == null) {
            throw ApiException(HttpStatus.NOT_FOUND, "User not found")
        }

        val variant = lichessMapper.mapToLichessVariant(lobby.variant)
        val lichessGame = LichessGame.create(variant)

        val game =
            Game(
                whitePlayerNickname = whitePlayerUser.nickname,
                blackPlayerNickname = blackPlayerUser.nickname,
                whitePlayerTime = lobby.time,
                blackPlayerTime = lobby.time,
                timeLimit = lobby.timeLimit,
                status = GameStatus.START,
                lobby = lobby,
                currentSide = GameSide.WHITE,
                allMoves = emptyList(),
                fen = lichessGame.fen,
                halfMoves = lichessGame.ply,
                fullMoves = lichessGame.fullMoveNumber,
                firstMoveDeadline = firstMoveDeadlineFrom(lobby, System.currentTimeMillis()),
            )

        val gameDto = self.saveGame(game)

        updateLichessGamesCache(game, lichessGame)
        publishGameState(gameDto)
        publishEvaluationEvent(game, null)

        runningGamesService.refreshAfterCommit(game)

        if (game.lobby.recordable) {
            eventPublisher.publishEvent(CreateLiveKitRoomEvent(game.id, game.currentRoundNumber))
            eventPublisher.publishEvent(StartRecordingEvent(game.id, game.currentRoundNumber))
        }
    }

    @Cacheable(value = [CACHE_GAMES], key = "#gameId")
    fun getGame(gameId: String): StompGameDto =
        loadGame(gameId).let {
            gameMapper.mapToStompDto(it)
        }

    fun getRounds(gameId: String): List<GameRoundDto> {
        val game = loadGame(gameId)
        return gameRoundRepository.findAllByGameIdOrderByNumberAsc(gameId).map { mapRound(game, it) }
    }

    fun getRound(
        gameId: String,
        roundNumber: Int,
    ): GameRoundDto {
        val game = loadGame(gameId)
        val round =
            gameRoundRepository.findByGameIdAndNumber(gameId, roundNumber)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Round $roundNumber for game $gameId not found")

        return mapRound(game, round)
    }

    /**
     * The caller's own games, as one PGN.
     *
     * Two queries for the whole export: `game_rounds.sans` is already a stored
     * space-joined SAN string, so nothing is replayed. Ids that are unknown, or
     * that belong to somebody else, are silently skipped rather than refused —
     * the list comes from a client-side view that can be stale, and answering
     * "that game exists but is not yours" is an oracle nobody needs.
     */
    fun exportPgn(
        userId: Long,
        gameIds: List<String>,
    ): String {
        val games = gameRepository.findOwnedByIds(gameIds, userId)

        if (games.isEmpty()) return ""

        val byId = games.associateBy { it.id }
        val rounds = gameRoundRepository.findAllByGameIdInOrderByGameIdAscNumberAsc(byId.keys)

        // Back into the order the caller asked for: they sorted the table, and
        // a file that comes back in database order has thrown that away.
        val requested = gameIds.withIndex().associate { (index, id) -> id to index }

        return PgnWriter.writeAll(
            rounds
                .mapNotNull { round -> byId[round.gameId]?.let { it to round } }
                .sortedWith(
                    compareBy({ requested[it.second.gameId] ?: Int.MAX_VALUE }, { it.second.number }),
                ),
        )
    }

    /**
     * Same split as [move]: the DB-critical work runs in [persistInteraction]
     * (short transaction), then the broadcasts and the running-games pushes
     * run after commit, so no DB connection is held across them.
     */
    fun processInteraction(
        authentication: Authentication,
        gameId: String,
        interaction: StompGameInteractionDto,
    ) = afterInteraction(
        gameId,
        interaction,
        refusingStaleState(gameId) { self.persistInteraction(authentication, gameId, interaction) },
    )

    /**
     * [processInteraction] for a player the server plays itself — a bot
     * (EG-882), which has no session to read a user from. Every rule a
     * player's command meets, it meets.
     */
    fun processInteractionAs(
        user: User,
        gameId: String,
        interaction: StompGameInteractionDto,
    ) = afterInteraction(
        gameId,
        interaction,
        refusingStaleState(gameId) { self.persistInteractionAs(user, gameId, interaction) },
    )

    private fun afterInteraction(
        gameId: String,
        interaction: StompGameInteractionDto,
        outcome: InteractionOutcome,
    ) {
        // Lost on time before the command came (EG-516): told and refused as
        // a late move is.
        if (outcome.flagFell) {
            publishGameState(gameMapper.mapToStompShortDto(outcome.gameDto))
            runningGamesService.refreshAfterCommit(outcome.updatedGame)

            throw GameException(
                StompErrorCode.GAME_NOT_STARTED,
                "The clock ran out before this command arrived",
                gameId,
            )
        }

        if (interaction.interaction == GameInteraction.REMATCH &&
            interaction.action == GameAction.CONFIRM
        ) {
            publishEvaluationEvent(outcome.updatedGame, null)
            // The new round cleared any grace window the last one left; tell
            // the table, or a stale "offline" banner stays up over round 2.
            gamePresenceService.publishSnapshot(outcome.updatedGame.id)
        }

        if (interaction.interaction == GameInteraction.REMATCH) {
            publishGameState(outcome.gameDto)
        } else {
            publishGameState(gameMapper.mapToStompShortDto(outcome.gameDto))
        }

        runningGamesService.refreshAfterCommit(outcome.game)

        // The video service last, as at round 1 (EG-524): the CONFIRM has
        // already armed the new white's first-move deadline, and the START
        // frame above is what tells them to move. Asked first, a LiveKit
        // that never answered held that frame while the deadline ran, and
        // the round was voided against a player who never saw it start.
        if (interaction.interaction == GameInteraction.REMATCH &&
            interaction.action == GameAction.CONFIRM &&
            outcome.updatedGame.lobby.recordable
        ) {
            eventPublisher.publishEvent(CreateLiveKitRoomEvent(outcome.updatedGame.id, outcome.updatedGame.currentRoundNumber))
            eventPublisher.publishEvent(StartRecordingEvent(outcome.updatedGame.id, outcome.updatedGame.currentRoundNumber))
        }
    }

    @Transactional
    fun persistInteraction(
        authentication: Authentication,
        gameId: String,
        interaction: StompGameInteractionDto,
    ): InteractionOutcome = persistInteractionAs(userService.getAuthenticatedUser(authentication), gameId, interaction)

    /** [persistInteraction] for a user already resolved — see [processInteractionAs]. */
    @Transactional
    fun persistInteractionAs(
        authenticatedUser: User,
        gameId: String,
        interaction: StompGameInteractionDto,
    ): InteractionOutcome {
        val game = loadGame(gameId)

        checkAccess(authenticatedUser, game)
        requireRound(interaction.roundNumber, game)

        // The side to move ran out of time before the command came (EG-516).
        // Whatever it is -- an answer to an offer, a takeback, a gift of time,
        // a resignation from either side -- the round is lost on time first,
        // as the sweep would have settled it, and the command is not applied:
        // a draw would replace the result, a takeback or +15 s would give the
        // flag back. Returned, not thrown, so the timeout commits.
        val onMove = game.currentSide
        val currentTime = now()
        val timeLeft = onMove?.let { clockLeft(game, it, currentTime) }

        if (onMove != null && timeLeft != null && timeLeft <= 0) {
            val settled =
                settleTimeout(
                    game,
                    onMove,
                    GameTimeout(
                        gameId = game.id,
                        roundNumber = game.currentRoundNumber,
                        loserSide = onMove,
                        loserClockMs = clockOf(game, onMove),
                        silentMs = game.lastMove?.let { currentTime - it.time } ?: 0L,
                        // Not necessarily the sender: classified as the sweep
                        // would have.
                        isLoserConnected = onMove !in gamePresenceService.offlineDeadlines(gameId).keys,
                    ),
                )

            return InteractionOutcome(game, settled.game, settled.gameDto, flagFell = true)
        }

        val updatedGame =
            when (interaction.interaction) {
                GameInteraction.DRAW -> draw(interaction, authenticatedUser, game)
                GameInteraction.RESIGN -> resign(authenticatedUser, game)
                GameInteraction.REVERT_MOVE -> revertMove(interaction, authenticatedUser, game)
                GameInteraction.CANCEL_GAME -> cancelGame(authenticatedUser, game)
                GameInteraction.REMATCH -> rematch(interaction, authenticatedUser, game)
                GameInteraction.ADD_TIME -> addTime(authenticatedUser, game)
            }

        val gameDto = self.saveGame(updatedGame)

        return InteractionOutcome(game, updatedGame, gameDto)
    }

    /**
     * What [persistInteraction]'s transaction produces for the post-commit work.
     * [game] is the pre-interaction entity (the running-games push takes its
     * players from it); [updatedGame] is the saved new state.
     * [flagFell]: the side to move had run out of time, so the command was not
     * applied and [updatedGame] is the game lost on time.
     */
    data class InteractionOutcome(
        val game: Game,
        val updatedGame: Game,
        val gameDto: StompGameDto,
        val flagFell: Boolean = false,
    )

    /**
     * Orchestrates a move: the DB-critical work runs in [persistMove] (a short
     * transaction), then the Redis cache updates, the running-games pushes and
     * the broadcasts run OUTSIDE any transaction — so a DB connection is not
     * held across Redis round-trips or the fan-out (that long connection-hold
     * was the write-path bottleneck under load).
     * Safe because game.lobby / players / moves are all EAGER, so the entity
     * stays fully usable after the transaction closes.
     */
    fun move(
        authentication: Authentication,
        gameId: String,
        gameMoveDto: StompGameMoveDto,
    ) = afterMove(gameId, refusingStaleState(gameId) { self.persistMove(authentication, gameId, gameMoveDto) })

    /**
     * [move] for a player the server plays itself — a bot (EG-882), which has
     * no session to read a user from. The move meets every rule a player's
     * does: the turn, the ply and round it names, the clock, the board.
     */
    fun moveAs(
        user: User,
        gameId: String,
        gameMoveDto: StompGameMoveDto,
    ) = afterMove(gameId, refusingStaleState(gameId) { self.persistMoveAs(user, gameId, gameMoveDto) })

    private fun afterMove(
        gameId: String,
        outcome: MoveOutcome,
    ) {
        // Lost on time before the move came (EG-516): the table hears how the
        // round ended, and the mover is refused as the sweep's loser is --
        // GAME_NOT_STARTED, met by the client with a silent resync. No clock,
        // board cache, evaluation or nudge: the round is over.
        if (outcome.flagFell) {
            publishGameState(gameMapper.mapToStompShortDto(outcome.gameDto))
            runningGamesService.refreshAfterCommit(outcome.updatedGame)

            throw GameException(
                StompErrorCode.GAME_NOT_STARTED,
                "The clock ran out before this move arrived",
                gameId,
            )
        }

        // The clock for the side now on move was armed by the save's commit
        // (EG-518), from the time of the ply.
        updateLichessGamesCache(outcome.updatedGame, outcome.lichessGame)

        publishGameState(gameMapper.mapToStompShortDto(outcome.gameDto))
        publishEvaluationEvent(outcome.updatedGame, outcome.updatedGame.lastMove?.number)
        runningGamesService.refreshAfterCommit(outcome.updatedGame)
    }

    /**
     * Nudge the player whose turn it now is — but only on an untimed board.
     *
     * A clocked game has both players sitting in front of it, so a notification
     * per half-move would be a database row, a STOMP frame and a device push
     * every few seconds, for nothing. `GameTimeLimit.UNLIMITED` is exactly what
     * `SpeedClassifier` calls CORRESPONDENCE: the board nobody is watching,
     * where the move can otherwise sit unnoticed for a day.
     *
     * Published inside [persistMove]'s transaction, from the state it saves
     * (EG-547). Its listener is a module listener, which Spring skips when no
     * transaction runs while Modulith keeps the publication: published after
     * the commit, the nudge waited five minutes or more for the resubmission
     * job. Inside, it is heard as the move commits, and is gone with a move
     * that rolls back.
     */
    private fun publishYourMove(
        game: Game,
        nextMoveSide: GameSide,
    ) {
        if (game.lobby.timeLimit != GameTimeLimit.UNLIMITED) return
        if (game.status != GameStatus.PROGRESS) return

        val toPlay = if (nextMoveSide == GameSide.WHITE) game.lobby.whitePlayer else game.lobby.blackPlayer
        val justMoved = if (nextMoveSide == GameSide.WHITE) game.lobby.blackPlayer else game.lobby.whitePlayer
        val toPlayId = toPlay?.id ?: return
        val justMovedId = justMoved?.id ?: return

        // A bot (EG-882) reads no notifications; it moves on its own tick.
        if (toPlay.isBot) return

        eventPublisher.publishEvent(YourMoveEvent(toPlayId, game.id, justMovedId, game.currentRoundNumber, game.moves.size))
    }

    @Transactional
    fun persistMove(
        authentication: Authentication,
        gameId: String,
        gameMoveDto: StompGameMoveDto,
    ): MoveOutcome = persistMoveAs(userService.getAuthenticatedUser(authentication), gameId, gameMoveDto)

    /** [persistMove] for a user already resolved — see [moveAs]. */
    @Transactional
    fun persistMoveAs(
        authenticatedUser: User,
        gameId: String,
        gameMoveDto: StompGameMoveDto,
    ): MoveOutcome {
        val game = loadGame(gameId)

        checkAccess(authenticatedUser, game)
        requireRound(gameMoveDto.roundNumber, game)

        if (!game.status.isInProgress && game.status !in
            listOf(
                GameStatus.OFFER_DRAW,
                GameStatus.OFFER_REVERT_MOVE,
                GameStatus.REVERT_MOVE,
            )
        ) {
            throw GameException(
                StompErrorCode.GAME_NOT_STARTED,
                "Game not in progress",
                game.id,
            )
        }

        // The saved game's board, never the cache's (GR-INTER-20).
        val lichessGame = boardOf(game)
        val currentMoveSide = lichessMapper.mapToGameSide(lichessGame.currentColor)

        // Whose move it is comes from the board; who is sending comes from the
        // session. Membership alone let either player move for the other.
        if (getSideByNickname(game, authenticatedUser) != currentMoveSide) {
            throw GameException(
                StompErrorCode.NOT_YOUR_TURN,
                "It is not your move",
                game.id,
            )
        }

        // The ply the client thinks it is playing, against the plies the row
        // holds -- the plies the board was replayed from. A duplicate, or a
        // frame replayed from an earlier position, names a ply the game has
        // moved past. Zero is a client that sends none: not checked.
        val expectedNumber = game.moves.size + 1

        if (gameMoveDto.number > 0 && gameMoveDto.number != expectedNumber) {
            throw GameException(
                StompErrorCode.MOVE_OUT_OF_ORDER,
                "Move ${gameMoveDto.number} on a board at ply ${game.moves.size}",
                game.id,
            )
        }

        // The time is read once: the flag is judged on it, and the move is
        // charged and stamped with it.
        val currentTime = now()
        val timeLeft = clockLeft(game, currentMoveSide, currentTime)

        // The mover's flag fell before the move came (EG-516). It is not
        // played -- nor judged, so an illegal one loses on time too: the flag
        // was first -- and the round is lost on time in this transaction, as
        // the sweep would have settled it. Returned, not thrown: an exception
        // would roll the timeout back with it. Checked after the turn and the
        // ply number, so a copy out of turn or of an earlier ply settles
        // nothing.
        if (timeLeft != null && timeLeft <= 0) {
            val settled =
                settleTimeout(
                    game,
                    currentMoveSide,
                    GameTimeout(
                        gameId = game.id,
                        roundNumber = game.currentRoundNumber,
                        loserSide = currentMoveSide,
                        loserClockMs = clockOf(game, currentMoveSide),
                        silentMs = game.lastMove?.let { currentTime - it.time } ?: 0L,
                        // They have just sent a move.
                        isLoserConnected = true,
                        lateByMs = -timeLeft,
                    ),
                )

            return MoveOutcome(settled.game, settled.gameDto, lichessGame, currentMoveSide.negate(), flagFell = true)
        }

        // A drop names itself by its UCI — scalachess's `P@e3`, a shape no move
        // has ever been sent in — and never by `d`, which clients have set on
        // every move made by dragging a piece.
        val played =
            if (gameMoveDto.uci.contains(DROP_MARKER)) {
                playDrop(game, lichessGame, gameMoveDto, currentMoveSide)
            } else {
                playMove(game, lichessGame, gameMoveDto)
            }

        val san = lichessGame.lastMoveSan.orElse(null)
        val uci = lichessGame.lastMoveUci.orElse(null)
        val nextMoveSide = currentMoveSide.negate()
        val sans = lichessGame.sans.joinToString(" ")

        val updatedGame =
            updatePlayerTimes(game, currentMoveSide, timeLeft)
                .let {
                    val lastMove =
                        GameMove(
                            game = it,
                            fromSquare = played.fromSquare,
                            toSquare = played.toSquare,
                            piece = played.piece,
                            isDrop = played.isDrop,
                            side = currentMoveSide,
                            time = currentTime,
                            whitePlayerTime = it.whitePlayerTime,
                            blackPlayerTime = it.blackPlayerTime,
                            san = san,
                            uci = uci,
                            roundNumber = it.currentRoundNumber,
                            number = it.moves.size + 1,
                            videoOffsetMs = computeVideoOffsetMs(it, currentTime),
                        )

                    it.copy(
                        currentSide = nextMoveSide,
                        fen = lichessGame.fen,
                        sans = sans,
                        halfMoves = lichessGame.ply,
                        fullMoves = lichessGame.fullMoveNumber,
                        allMoves = it.allMoves + listOf(lastMove),
                    )
                }.let {
                    if (it.status in
                        listOf(
                            GameStatus.OFFER_DRAW,
                            GameStatus.OFFER_REVERT_MOVE,
                            GameStatus.REVERT_MOVE,
                        )
                    ) {
                        // A move over a standing offer is the implicit decline —
                        // and must take the offer with it, or the board reads
                        // PROGRESS while every later offer is refused as
                        // OFFER_ALREADY_SENT by a name nobody can see. Back to
                        // where the board is, though: with fewer than two plies
                        // on it (a takeback to nothing, then white's move) that
                        // is START — PROGRESS is the status the clock starts on,
                        // and black has not moved yet.
                        it.copy(
                            status = if (it.moves.size >= 2) GameStatus.PROGRESS else GameStatus.START,
                            offerNickname = null,
                        )
                    } else {
                        it
                    }
                }.let {
                    if (currentMoveSide == GameSide.BLACK && it.status == GameStatus.START) {
                        it.copy(
                            status = GameStatus.PROGRESS,
                        )
                    } else {
                        it
                    }
                }.let {
                    // White's first move puts black's on the deadline; black's
                    // takes it off.
                    it.copy(
                        firstMoveDeadline = if (it.moves.size == 1) firstMoveDeadlineFrom(it.lobby, currentTime) else null,
                    )
                }.let {
                    when {
                        lichessGame.isCheckMate -> {
                            declareCheckmate(it, currentMoveSide)
                        }

                        // Stalemate is NOT covered by autoDraw — scalachess reports
                        // it separately — so without this arm a stalemated player
                        // sat with no legal moves until their clock ran out.
                        lichessGame.isStaleMate -> {
                            declareDraw(it, GameConclusionReason.STALEMATE)
                        }

                        // Deliberately not `isInsufficientMaterial`: that is the
                        // wrapper's name for scalachess's opponentHasInsufficientMaterial,
                        // the TIMEOUT predicate — "the side not to move cannot mate".
                        // It is true of a lone king facing a king and rook, so
                        // including it drew every won K+R endgame the moment the
                        // losing side moved, and handed both stakes back.
                        lichessGame.isAutoDraw -> {
                            declareDraw(it, autoDrawReason(lichessGame))
                        }

                        else -> {
                            it
                        }
                    }
                }

        val gameDto = self.saveGame(updatedGame)

        publishYourMove(updatedGame, nextMoveSide)

        return MoveOutcome(updatedGame, gameDto, lichessGame, nextMoveSide)
    }

    /**
     * What [persistMove]'s transaction produces for the post-commit move work.
     * [flagFell]: the mover's clock had run out, so the move was not played and
     * [updatedGame] is the game lost on time.
     */
    data class MoveOutcome(
        val updatedGame: Game,
        val gameDto: StompGameDto,
        val lichessGame: LichessGame,
        val nextMoveSide: GameSide,
        val flagFell: Boolean = false,
    )

    /** What the board took from a ply, for its row: a drop has no square it came from. */
    private data class PlayedPly(
        val fromSquare: String?,
        val toSquare: String,
        val piece: Char,
        val isDrop: Boolean?,
    )

    private fun playMove(
        game: Game,
        lichessGame: LichessGame,
        gameMoveDto: StompGameMoveDto,
    ): PlayedPly {
        val fromSquare =
            gameMoveDto.fromSquare ?: throw GameException(
                StompErrorCode.MOVE_NOT_VALID,
                "A move names the square it is made from",
                game.id,
            )
        val toSquare = gameMoveDto.toSquare
        val lichessFromSquare = LichessGame.getSquareFromKey(fromSquare).asInt
        val lichessToSquare = LichessGame.getSquareFromKey(toSquare).asInt
        val piece =
            lichessGame.getPieceAt(lichessFromSquare).orElseThrow {
                GameException(
                    StompErrorCode.NO_PIECE_AT_SQUARE,
                    "No piece at specified square",
                    game.id,
                )
            }

        val promotion = gameMoveDto.promotion

        if (promotion != null) {
            validateMove(
                game,
                lichessGame,
                lichessFromSquare,
                lichessToSquare,
                promotion.lowercaseChar(),
            )

            lichessGame.move(lichessFromSquare, lichessToSquare, promotion.lowercaseChar())
        } else {
            validateMove(game, lichessGame, lichessFromSquare, lichessToSquare)
            lichessGame.move(lichessFromSquare, lichessToSquare)
        }

        return PlayedPly(fromSquare, toSquare, piece, isDrop = null)
    }

    /**
     * A crazyhouse drop: a piece from the mover's hand put on an empty square.
     *
     * The rules are scalachess's — the piece must be in hand, the square
     * empty, a pawn off the first and last ranks, and a check answered like
     * any move — so everything the board refuses is refused here, as an
     * illegal move. The wrapper takes the role in lower case only; the UCI
     * spells it in upper case whichever side drops.
     */
    private fun playDrop(
        game: Game,
        lichessGame: LichessGame,
        gameMoveDto: StompGameMoveDto,
        side: GameSide,
    ): PlayedPly {
        val drop = DROP_UCI.matchEntire(gameMoveDto.uci)
        val square = drop?.groupValues?.get(2)

        if (drop == null || square != gameMoveDto.toSquare) {
            throw GameException(
                StompErrorCode.MOVE_NOT_VALID,
                "Not a drop: ${gameMoveDto.uci} to ${gameMoveDto.toSquare}",
                game.id,
            )
        }

        if (game.lobby.variant != GameVariant.CRAZY_HOUSE) {
            throw GameException(
                StompErrorCode.MOVE_NOT_VALID,
                "Pieces are dropped in crazyhouse only",
                game.id,
            )
        }

        val role = drop.groupValues[1].single()

        try {
            lichessGame.drop(LichessGame.getSquareFromKey(square).asInt, role.lowercaseChar())
        } catch (e: RuntimeException) {
            throw GameException(
                StompErrorCode.MOVE_NOT_VALID,
                "Drop ${gameMoveDto.uci} is illegal: ${e.message}",
                game.id,
            )
        }

        return PlayedPly(
            fromSquare = null,
            toSquare = square,
            piece = if (side == GameSide.WHITE) role else role.lowercaseChar(),
            isDrop = true,
        )
    }

    /**
     * Run a command's transaction, and answer a lost optimistic-lock race like
     * any other refusal.
     *
     * [Game] carries `@Version`: a move or interaction computed from a board
     * another write has since replaced -- the opponent, a timer sweep, the
     * other replica -- fails in [saveGame] instead of overwriting the newer row.
     * The transaction has rolled back by the time this catches it, so the
     * client gets the two things it needs: a named error on the game's error
     * topic, and the committed frame republished so its board resyncs. Never
     * retried here: the command was decided against a board that is gone, and
     * a retry would only turn one refusal into a different one.
     *
     * Two exception flavours because two rows are versioned: the games row fails
     * as jakarta's [OptimisticLockException] (an explicit flush through the
     * shared EntityManager proxy, which Spring does not translate), while a
     * `user_balances` conflict inside the same transaction arrives as Spring's
     * [OptimisticLockingFailureException] through the repository proxy. The third
     * flavour is the same race seen from the `moves` primary key when the two
     * writers are two copies of one move — recognised by the constraint's name
     * ([isCollidingMoveRow]), so that every other integrity failure stays what it is.
     * A deadlock is the fourth: a staked rematch writes two balance rows in one
     * transaction, and another transaction over the same pair can lose to it —
     * Spring's [PessimisticLockingFailureException] through a repository, jakarta's
     * [PessimisticLockException] through the EntityManager.
     */
    private fun <T> refusingStaleState(
        gameId: String,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: OptimisticLockException) {
            throw staleState(gameId, e)
        } catch (e: OptimisticLockingFailureException) {
            throw staleState(gameId, e)
        } catch (e: PessimisticLockingFailureException) {
            throw staleState(gameId, e)
        } catch (e: PessimisticLockException) {
            throw staleState(gameId, e)
        } catch (e: PersistenceException) {
            throw if (e.isCollidingMoveRow()) staleState(gameId, e) else e
        } catch (e: DataIntegrityViolationException) {
            throw if (e.isCollidingMoveRow()) staleState(gameId, e) else e
        }

    private fun staleState(
        gameId: String,
        cause: Exception,
    ): GameException {
        log.info("Game {} changed under a command; refused as stale: {}", gameId, cause.message)
        publishGameState(gameId)

        return GameException(
            StompErrorCode.GAME_STATE_STALE,
            "The game changed before your action was applied",
            gameId,
        )
    }

    fun rematch(
        interaction: StompGameInteractionDto,
        user: User,
        game: Game,
    ): Game =
        processRematchOffer(interaction, user, game).let { processedGame ->
            if (interaction.action == GameAction.CONFIRM) {
                clearLastRoundTriggers(processedGame.id)

                val lichessVariant =
                    lichessMapper.mapToLichessVariant(processedGame.lobby.variant)
                val lichessGame = LichessGame.create(lichessVariant)

                updateLichessGamesCache(processedGame, lichessGame)

                // Colours alternate (EG-501): round 1 is played as the lobby
                // seated it, and every rematch swaps the seats, so the player
                // who had black has white and the first move. The rounds
                // already played keep the seats they were played in.
                keepRoundSeats(processedGame)

                // The evaluation is not the merge's to write (EG-548): the
                // nulls on the copy below are for its frame, this is the row's.
                gameRepository.clearEvaluation(processedGame.id)

                processedGame
                    .withSeatsSwapped()
                    .copy(
                        blackPlayerTime = processedGame.lobby.time,
                        currentSide = GameSide.WHITE,
                        fen = lichessGame.fen,
                        halfMoves = lichessGame.ply,
                        fullMoves = lichessGame.fullMoveNumber,
                        sans = null,
                        evaluationCp = null,
                        evaluationMate = null,
                        evaluationDepth = null,
                        evaluationBestMove = null,
                        evaluationEngine = null,
                        offerNickname = null,
                        rematchOffered = null,
                        // A fresh round has not been concluded by anyone yet, nor for
                        // any reason, nor settled for any stake; leaving the previous
                        // round's values would put its ending under the new board's
                        // moves and report a payout nobody has played for.
                        concludedBy = null,
                        conclusionReason = null,
                        stakeAmount = null,
                        rakeAmount = null,
                        settled = null,
                        settledAt = null,
                        status = GameStatus.START,
                        currentRoundNumber = processedGame.currentRoundNumber + 1,
                        whitePlayerTime = processedGame.lobby.time,
                        winnerSide = null,
                        // Every round's first moves are on the deadline, not only
                        // the first round's.
                        firstMoveDeadline = firstMoveDeadlineFrom(processedGame.lobby, System.currentTimeMillis()),
                    )
            } else {
                processedGame
            }
        }

    /**
     * Writes the seats [game] has now onto each of its rounds whose row has
     * none — a row a build before EG-501 wrote, mid-deploy. Called before a
     * rematch swaps the seats: such a row reads as the game's seats, which
     * after the swap are the other way round, and would credit its result,
     * its stake and its rating to the wrong player.
     */
    private fun keepRoundSeats(game: Game) {
        val now = game.seats

        gameRoundRepository
            .findAllByGameIdOrderByNumberAsc(game.id)
            .filter {
                it.whitePlayerId == null ||
                    it.blackPlayerId == null ||
                    it.whitePlayerNickname == null ||
                    it.blackPlayerNickname == null
            }.forEach { round ->
                round.whitePlayerId = round.whitePlayerId ?: now.whitePlayerId
                round.blackPlayerId = round.blackPlayerId ?: now.blackPlayerId
                round.whitePlayerNickname = round.whitePlayerNickname ?: now.whiteNickname
                round.blackPlayerNickname = round.blackPlayerNickname ?: now.blackNickname
                gameRoundRepository.save(round)
            }
    }

    /**
     * The one place a game row is written (the architecture test
     * `GameAggregateWriteBoundaryTest` holds every other class to that).
     *
     * `Game` carries `@Version`, so the merge below is refused with an
     * `OptimisticLockException` when [game] was copied from a snapshot the
     * database has moved past -- the STOMP entry points answer that with
     * [StompErrorCode.GAME_STATE_STALE]. Two consequences for callers: the copy
     * they passed in keeps the version it was loaded with while the row (and
     * the loaded instance the copy came from, which the merge writes onto) is
     * one ahead, so neither object may be saved again in the same transaction;
     * and anything read from the loaded instance after this call sees the
     * post-save state, `updatedAt` included.
     */
    @CachePut(value = [CACHE_GAMES], key = "#game.id")
    @Transactional
    fun saveGame(game: Game): StompGameDto {
        // Once a game is terminal, record its engaged play time from the (eagerly
        // loaded) moves. Recomputed on each terminal save so rematch rounds added
        // after an earlier conclusion are included.
        val terminal =
            if (!game.status.isInProgress) {
                game.copy(durationMs = GameDuration.engagedDurationMs(game.allMoves))
            } else {
                game
            }

        // The first-move deadline stands only while a first move is due: the
        // save that ends the round, or that lands black's first move, drops it.
        // An offer's id stands only while the offer does: whatever took the
        // offer away -- an answer, a resignation, a move over it, a new round --
        // the save takes the id along, so no frame names an offer that is gone.
        val firstMoveDeadline = terminal.firstMoveDeadline?.takeIf { awaitsFirstMove(terminal) }
        val offerId = terminal.offerId?.takeIf { terminal.offerNickname != null }
        val finalized =
            if (firstMoveDeadline != terminal.firstMoveDeadline || offerId != terminal.offerId) {
                terminal.copy(firstMoveDeadline = firstMoveDeadline, offerId = offerId)
            } else {
                terminal
            }

        val saved =
            if (finalized.createdAt == null) {
                entityManager.persist(finalized)
                finalized
            } else {
                entityManager.merge(finalized)
            }

        entityManager.flush()
        indexFirstMoveDeadline(saved.id, firstMoveDeadline, wasIndexed = game.firstMoveDeadline != null)
        // The move clock, as this row has it, once it is committed (EG-518):
        // every save of a timed game arms or disarms it, from the version the
        // save wrote. A save that rolls back writes nothing.
        if (saved.lobby.timeLimit == GameTimeLimit.LIMITED) afterCommit { armClock(saved) }
        syncCurrentRound(saved)

        val score = seriesScoreOf(saved)

        creditReferrals(saved)
        creditTrophies(saved)
        creditTournament(saved)
        publishGameConcluded(saved)

        return gameMapper.mapToStompDto(saved.copy(whitePlayerScore = score.white, blackPlayerScore = score.black))
    }

    /**
     * The series score [game]'s frame carries: the row's once this save is
     * written, never the copy's (EG-549). A copy carries the score its command
     * read, and a fair-play verdict may have recounted it since.
     *
     * Recounted first, from the rounds, by a save that can change what it
     * counts: one off the board -- the save that decides a round, and every
     * later save of a finished one, which puts a stale count right -- and the
     * rematch's, which opens the next round and swaps the seats the score is
     * read by. Under the row's lock, taken before the recount: this save's
     * write holds it already when it changed the row, and a verdict waits for
     * it, or this save waited for the verdict.
     */
    private fun seriesScoreOf(game: Game): SeriesScoreCounters {
        if (!game.status.isInProgress || game.status == GameStatus.START) {
            gameRepository.lockRow(game.id)
            gameRepository.recountSeriesScore(game.id, GameStatus.FINISHED)
        }

        return gameRepository.findSeriesScore(game.id)
    }

    /**
     * Keeps the sweep's index of first-move deadlines in step with the row, once
     * the row is committed: an index entry ahead of its row would settle a round
     * on a deadline that rolled back.
     */
    private fun indexFirstMoveDeadline(
        gameId: String,
        deadline: Date?,
        wasIndexed: Boolean,
    ) {
        if (deadline != null) {
            afterCommit { redisTemplate.opsForZSet().add(FIRST_MOVE_DEADLINES, gameId, deadline.time.toDouble()) }
        } else if (wasIndexed) {
            afterCommit { redisTemplate.opsForZSet().remove(FIRST_MOVE_DEADLINES, gameId) }
        }
    }

    /**
     * Announce that a round is over, for anything that studies a game after the
     * fact — post-game analysis and, through it, fair-play scoring.
     *
     * Published here rather than from each terminal transition because this is
     * the one funnel they all pass through, and `currentRoundNumber` still names
     * the round that just concluded: a rematch increments it in a later save.
     *
     * Fired on every terminal save, so a rematch re-announces the earlier round.
     * Consumers are idempotent, exactly like the three credit calls above.
     */
    private fun publishGameConcluded(game: Game) {
        if (game.status !in GameStatus.FINISHED) return

        eventPublisher.publishEvent(
            GameConcludedEvent(
                gameId = game.id,
                roundNumber = game.currentRoundNumber,
                variant = game.lobby.variant,
                staked = game.lobby.bet > BigDecimal.ZERO,
                plies = game.moves.size,
                botGame = game.hasBot,
            ),
        )
    }

    /**
     * Tell the referral programme both sides finished a paid game — an invitee's
     * first one turns their referral ACTIVE and accrues the referrer's reward.
     * Only concluded (not cancelled) staked games count.
     *
     * Called on every terminal save, so it runs again for each rematch round on
     * an already-finished game; the port is idempotent per invitee, which is
     * what keeps one friend worth one reward.
     */
    private fun creditReferrals(game: Game) {
        if (game.status !in GameStatus.FINISHED) return
        if (game.lobby.bet <= BigDecimal.ZERO) return

        listOfNotNull(game.lobby.whitePlayer?.id, game.lobby.blackPlayer?.id)
            .forEach { referralPort.recordPaidGameFinished(it) }
    }

    /**
     * Invalidate both players' trophy progress so the next profile view
     * recomputes it.
     *
     * Unlike [creditReferrals] this does not require a stake: Night Owl and
     * Arch-Rivals count casual games too, and it is each trophy's own query that
     * decides what a stake means to it — not this hook. Re-running per rematch
     * round is harmless, since marking an already-stale row costs one update.
     */
    private fun creditTrophies(game: Game) {
        if (game.status !in GameStatus.FINISHED) return
        // Beating a bot (EG-882) earns no trophy.
        if (game.hasBot) return

        listOfNotNull(game.lobby.whitePlayer?.id, game.lobby.blackPlayer?.id)
            .forEach { trophyPort.recordGameFinished(it) }
    }

    /**
     * Score a finished tournament pairing on its arena board.
     *
     * Synchronous rather than an async listener: the pairing tick fires every
     * second, and a player whose points and streak flag are not yet written
     * would be re-paired and scored at the wrong multiplier on their next game.
     * The port is fail-soft, and the tournament's own sweep reconciles anything
     * it swallowed.
     *
     * A cancelled or abandoned pairing is reported as void, which scores zero
     * for both — deliberately not a draw, which pays a point each.
     */
    private fun creditTournament(game: Game) {
        if (game.status.isInProgress) return
        if (game.lobby.type != GameType.TOURNAMENT) return

        val winnerUserId =
            when (game.winnerSide) {
                GameSide.WHITE -> game.lobby.whitePlayer?.id
                GameSide.BLACK -> game.lobby.blackPlayer?.id
                null -> null
            }

        // The side that never made its first move: the one the win went
        // against. Any other ending names nobody.
        val absentUserId =
            when (game.winnerSide.takeIf { game.conclusionReason == GameConclusionReason.NO_FIRST_MOVE }) {
                GameSide.WHITE -> game.lobby.blackPlayer?.id
                GameSide.BLACK -> game.lobby.whitePlayer?.id
                null -> null
            }

        tournamentPort.recordGameFinished(
            gameId = game.id,
            winnerUserId = winnerUserId,
            isVoid = game.status !in GameStatus.FINISHED,
            absentUserId = absentUserId,
        )
    }

    fun publishGameState(gameDto: StompGameShortDto) {
        eventPublisher.publishEvent(StompSendEvent(String.format(TOPIC_GAME_ID, gameDto.id), gameDto))
    }

    fun publishGameState(gameDto: StompGameDto) {
        eventPublisher.publishEvent(StompSendEvent(String.format(TOPIC_GAME_ID, gameDto.id), gameDto))
    }

    /**
     * The snapshot a SUBSCRIBE gets also names where the round started: a board
     * built from the variant alone starts where the variant says (Chess960, a
     * back rank of its own), and a client joining mid-round could not replay one
     * ply without it. A round at its start is its own start; otherwise the
     * round row has it — one lookup per subscription, none per move, which is
     * why it is added here rather than in the mapper the cache is filled from.
     */
    private fun StompGameDto.namingTheStart(): StompGameDto {
        if (halfMoves == 0) return copy(startFen = fen)

        val round = currentRoundNumber ?: return this

        return copy(startFen = gameRoundRepository.findByGameIdAndNumber(id, round)?.startFen)
    }

    /**
     * The board as a client subscribing to it gets it: the game, or the lobby
     * still waiting for its opponent. Neither one is the game's own refusal.
     */
    fun snapshotOf(gameId: String): StompGameDto =
        try {
            self.getGame(gameId).namingTheStart()
        } catch (e: GameException) {
            try {
                getEphemeralGameState(lobbyService.getGame(gameId))
            } catch (_: ApiException) {
                throw e
            }
        }

    fun publishGameState(gameId: String) {
        val gameDto = snapshotOf(gameId)

        eventPublisher.publishEvent(StompSendEvent(String.format(TOPIC_GAME_ID, gameDto.id), gameDto))
    }

    /**
     * Abandon a single stale in-progress game *through the service layer* so
     * games_cache, LiveKit resources and the timer deadline all stay consistent —
     * unlike a raw DB status edit, which orphans them (stale cache -> spurious
     * /recording/token 400). Idempotent: an already-terminal game is left as-is.
     * No commission (system-initiated, not a player) and no rating settlement (a
     * cancelled game has no result).
     *
     * **Both stakes are refunded.** A cancelled game has no result, so nobody won
     * the pot and there is nothing to settle — leaving the escrow reserved would
     * hold two players' money against a game that will never finish. This is also
     * the promise the maintenance wall makes out loud ("if a game can't resume
     * within 24 hours it is voided: both stakes refunded in full"), so it has to
     * be true here or that copy is a lie. [MoneyService.cancelReserve] is keyed on
     * the LOBBY id, not the game id, and is idempotent — a re-run releases nothing
     * because nothing is held.
     */
    @Transactional
    fun abandonStaleGame(gameId: String): AbandonOutcome {
        val game = loadGame(gameId)

        if (!game.status.isInProgress) return AbandonOutcome.SKIPPED

        // Both stakes move before the abandoner's users row is written; a
        // rating settlement locks that row before it moves money (EG-508).
        lockPlayers(game)

        cleanUp(game)

        // Decided before the save: the merge writes the CANCEL copy onto this very
        // instance and the flush stamps a fresh `updatedAt` on it, so afterwards
        // the idle window would read as empty and no outage could ever excuse it.
        val atFault = isPlayerAtFault(game)

        // Refund first so the saved row can state what the refund did; the frame
        // published below is the one the result screen reads.
        val refunded = moneyService.cancelReserve(game.lobby.id)

        val dto =
            self.saveGame(
                stampRefund(
                    game.copy(
                        status = GameStatus.CANCEL,
                        conclusionReason = GameConclusionReason.ABORTED,
                    ),
                    refunded,
                ),
            )
        publishGameState(dto)
        // Running no more, for either player, once the void commits (EG-517).
        runningGamesService.refreshAfterCommit(game)

        if (atFault) penalizeAbandoner(game)

        return AbandonOutcome.ABANDONED
    }

    /**
     * Whether the silence was a player's and not ours.
     *
     * The sweep cannot see WHY a game stopped — only that it has not moved for
     * 24 hours. If the platform was down for part of that window, the side that
     * happens to be on move did not walk away; they had nowhere to move to. An
     * outage would otherwise void every live game on the platform and dock
     * somebody's reputation for each one.
     *
     * Fails towards NOT blaming: if the window table cannot be read, nobody is
     * penalized. A missed penalty costs a little fairness in one direction; a
     * wrong one costs it in the other, and only the wrong one is visible to the
     * player it lands on.
     */
    private fun isPlayerAtFault(game: Game): Boolean {
        val idleSince = game.updatedAt?.toInstant() ?: return false

        return try {
            !maintenanceState.wasDownBetween(idleSince, Instant.now())
        } catch (e: Exception) {
            log.warn("Could not check maintenance history for game {}: {}", game.id, e.message)

            false
        }
    }

    /**
     * Dock the reputation of the side that let the game go stale without
     * resigning. White is to move on an even half-move count, black on odd, so
     * the side to move is the one who left. Only real two-player games are
     * penalized — a game missing an opponent nickname is skipped.
     */
    private fun penalizeAbandoner(game: Game) {
        val white = game.whitePlayerNickname
        val black = game.blackPlayerNickname

        if (white == null || black == null) return

        val abandoner = if (game.halfMoves % 2 == 0) white else black
        reputationPort.recordLeftGame(abandoner, game.id)
    }

    /**
     * Abandon every in-progress game whose last update is older than [abandonAfter].
     * Not transactional itself — each game is abandoned in its own transaction via
     * the self proxy, so one failure doesn't roll back the batch.
     */
    fun abandonStaleGames(abandonAfter: Duration): AbandonSummary {
        val threshold = Date.from(Instant.now().minus(abandonAfter))
        val ids = gameRepository.findStaleInProgressIds(inProgressStatuses, threshold)

        var abandoned = 0
        var skipped = 0
        var failed = 0

        ids.forEach { id ->
            try {
                when (self.abandonStaleGame(id)) {
                    AbandonOutcome.ABANDONED -> abandoned++
                    AbandonOutcome.SKIPPED -> skipped++
                }
            } catch (e: Exception) {
                failed++
                log.warn("Failed to abandon stale game {}: {}", id, e.message)
            }
        }

        log.info("Stale-game abandon: abandoned={}, skipped={}, failed={}", abandoned, skipped, failed)

        return AbandonSummary(abandoned, skipped, failed)
    }

    private fun cancelGame(
        user: User,
        game: Game,
    ): Game {
        // Only before both sides have moved — counted on the board, not read
        // off the status. REVERT_MOVE alone used to qualify, so a takeback
        // granted at any ply reopened the abort: a losing player on a staked
        // board could ask for one and, once it was granted, void the game
        // instead of losing it.
        if (!game.status.isInProgress || game.moves.size >= 2) {
            throw GameException(
                StompErrorCode.UNABLE_TO_CANCEL_GAME,
                "Cannot cancel a game in progress",
                game.id,
            )
        }

        cleanUp(game)

        // Refund before the penalty, not after. chargeCancelPenalty charges
        // min(available, cancelPenalty), and until the escrow is released the
        // stake is still sitting in pendingAmount — so charging first reads an
        // available balance the player does not actually have.
        val refunded = moneyService.cancelReserve(game.lobby.id)

        moneyService.chargeCancelPenalty(user, game.lobby.id)

        return stampRefund(
            game.copy(
                status = GameStatus.CANCEL,
                conclusionReason = GameConclusionReason.ABORTED,
            ),
            refunded,
        )
    }

    /**
     * A command names the round it was sent in (EG-478). The board's state
     * refuses most late copies of a command, but not one arriving after a
     * rematch has put the board back where the command is valid again: a
     * resignation, an abort, a gift of time, an accepted rematch or a first
     * move from the round before would act on this one. Read against the row,
     * like the ply. Zero is a client that sends none: not checked.
     */
    private fun requireRound(
        roundNumber: Int,
        game: Game,
    ) {
        if (roundNumber > 0 && roundNumber != game.currentRoundNumber) {
            throw GameException(
                StompErrorCode.ROUND_MISMATCH,
                "A command for round $roundNumber on a board in round ${game.currentRoundNumber}",
                game.id,
            )
        }
    }

    /**
     * An accept or a decline names the offer it answers (EG-478). Once that
     * offer has been withdrawn, declined or answered and another one made, the
     * board reads as it did when the answer was sent; only the offer's id tells
     * a late copy from an answer to the offer standing. Null is a client that
     * sends none: not checked.
     */
    private fun requireStandingOffer(
        interaction: StompGameInteractionDto,
        game: Game,
    ) {
        val named = interaction.offerId ?: return

        if (named != game.offerId) {
            throw GameException(
                StompErrorCode.OFFER_MISMATCH,
                "The answer names an offer that no longer stands",
                game.id,
            )
        }
    }

    /** A fresh offer's id: the frame names it, and the answer names it back. */
    private fun newOfferId(): String = UUID.randomUUID().toString()

    private fun checkAccess(
        user: User,
        game: Game,
    ) {
        if (game.whitePlayerNickname != user.nickname && game.blackPlayerNickname != user.nickname) {
            throw GameException(
                StompErrorCode.USER_NOT_IN_GAME,
                "User is not in the game",
                game.id,
            )
        }
    }

    /**
     * Drops what the last round left in Redis that could still decide the next
     * one: its clock (payload and deadline) and any disconnect grace window.
     *
     * cleanUp does this when a round ends, but both can be written after it: a
     * move writes its timer once its own commit is done, and a disconnect
     * records its window after reading the player's live games. Either one
     * that raced the end of a round survives it, and the rematch that puts the
     * board back in progress would let it time out or forfeit the new round.
     * The deadline and the presence removals are deferred to the commit, like
     * cleanUp's: a rematch that rolls back leaves the finished board as it
     * was.
     *
     * The capture lapses go too (GR-PRES-17): a lapse is keyed by side, and
     * the new round swaps the seats (EG-501), so one the monitor armed as the
     * last round ended would run against the other player.
     */
    private fun clearLastRoundTriggers(gameId: String) {
        evictGameTimersFromCache(gameId)
        removeTimerDeadlineAfterCommit(gameId)
        afterCommit { gamePresenceService.clear(gameId) }
        afterCommit { captureLapses.clear(gameId) }
    }

    private fun cleanUp(game: Game) {
        // Stop first so the Egress finalizes the mp4 cleanly before the
        // room goes away. Both events run AFTER_COMMIT, in publish order.
        eventPublisher.publishEvent(StopRecordingEvent(game.id, game.currentRoundNumber))
        eventPublisher.publishEvent(DeleteLiveKitRoomEvent(game.id, game.currentRoundNumber))

        evictLichessGameFromCache(game.id)
        evictGameTimersFromCache(game.id)
        removeTimerDeadlineAfterCommit(game.id)

        // A finished game cannot be forfeited: drop any grace window still armed
        // against a disconnected player, whichever way the game actually ended.
        // Once the end commits, not before: cleared ahead of a save that rolls
        // back (an optimistic-lock conflict, EG-450), a forfeit lost the window
        // that would retry it and a live game lost its grace window (EG-456).
        afterCommit { gamePresenceService.clear(game.id) }

        // The capture lapses end with the round too (GR-PRES-17), and for the
        // same reason only once the end commits: a capture forfeit that rolls
        // back keeps the lapse that retries it.
        afterCommit { captureLapses.clear(game.id) }
    }

    /**
     * Drop the game's deadline from the ZSET index, but only once the surrounding
     * transaction commits. Mirrors the transaction-aware cache eviction: on a
     * rollback the deadline stays, so the next scheduler tick retries the
     * transition (the Redis claim in [checkGameTimers] keeps that idempotent).
     * Removing it immediately would lose the timeout on rollback -> stuck game.
     */
    private fun removeTimerDeadlineAfterCommit(gameId: String) {
        afterCommit { redisTemplate.opsForZSet().remove(TIMER_DEADLINES, gameId) }
    }

    /**
     * Runs [action] once the surrounding transaction commits, and never if it
     * rolls back: the Redis side of a game (its deadline, its grace windows) must
     * not run ahead of the row it describes. Outside a transaction there is
     * nothing to wait for, so it runs at once.
     *
     * Run on completion, not in `afterCommit`: Spring clears the transaction's
     * synchronizations only before completion, and the cache manager is
     * transaction-aware -- a cache write made from `afterCommit` finds them
     * still open, registers itself for an `afterCommit` that has already run,
     * and is lost. The takeback's board cache was (EG-539).
     */
    private fun afterCommit(action: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action()

            return
        }

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) action()
                }
            },
        )
    }

    private fun declareCheckmate(
        game: Game,
        side: GameSide,
    ): Game =
        game
            .copy(
                status = GameStatus.FINISH,
                conclusionReason = GameConclusionReason.CHECKMATE,
                currentSide = null,
                winnerSide = side,
            ).also { cleanUp(it) }
            .let { settleRating(it) }

    /**
     * [proposedBy] names the player whose draw offer was accepted, and is null
     * for a draw the rules produced on their own — stalemate, threefold, the
     * fifty-move rule. That is the only thing separating the two afterwards.
     */

    /**
     * Which rule fired, for a draw the engine declared on its own.
     *
     * `autoDraw` is exactly the fifty-move rule or a dead position in the
     * standard variant — verified against the engine in `DrawRulesTest`, which
     * also pins that repetition does NOT reach here: scalachess leaves threefold
     * claimable rather than automatic, and the product offers no way to claim it.
     *
     * The halfmove clock is field five of the FEN. A FEN short of six fields
     * reads as zero, which classifies as a dead position — the safer wrong
     * answer of the two, since a fifty-move draw needs a clock at 100 to exist
     * at all.
     */
    private fun autoDrawReason(lichessGame: LichessGame): GameConclusionReason =
        if (halfMoveClockOf(lichessGame.fen) >= FIFTY_MOVE_PLIES) {
            GameConclusionReason.FIFTY_MOVE
        } else {
            GameConclusionReason.INSUFFICIENT_MATERIAL
        }

    private fun halfMoveClockOf(fen: String?): Int = fen?.split(" ")?.getOrNull(4)?.toIntOrNull() ?: 0

    private fun declareDraw(
        game: Game,
        reason: GameConclusionReason,
        proposedBy: String? = null,
    ): Game =
        game
            .copy(
                status = GameStatus.DRAW,
                currentSide = null,
                winnerSide = null,
                concludedBy = proposedBy,
                conclusionReason = reason,
            ).also { cleanUp(it) }
            .let { settleRating(it) }

    private fun draw(
        interaction: StompGameInteractionDto,
        user: User,
        game: Game,
    ): Game {
        // Captured before processOffer runs: the accept nulls `offerNickname` in
        // place, and there is no audit row or system message to recover who
        // proposed the draw from afterwards.
        val proposedBy = game.offerNickname

        return processOffer(interaction, user, game, GameStatus.OFFER_DRAW).let {
            if (interaction.action == GameAction.CONFIRM) {
                declareDraw(it, GameConclusionReason.AGREEMENT, proposedBy)
            } else {
                it
            }
        }
    }

    private fun evictLichessGameFromCache(gameId: String) {
        cacheManager.getCache(CACHE_LICHESS_GAMES)!!.evict(gameId)
    }

    private fun evictGameTimersFromCache(gameId: String) {
        cacheManager.getCache(CACHE_GAME_TIMERS)!!.evict(gameId)
    }

    private fun getEphemeralGameState(lobbyGameDto: LobbyGameDto): StompGameDto =
        StompGameDto(
            blackPlayerScore = 0,
            blackPlayerTime = lobbyGameDto.time,
            fullMoves = 0,
            halfMoves = 0,
            id = lobbyGameDto.id,
            lobby = lobbyMapper.mapToStompDto(lobbyGameDto),
            currentRoundNumber = 0,
            moves = emptyList(),
            rematchOffered = false,
            status = GameStatus.WAITING_FOR_OPPONENT,
            whitePlayerScore = 0,
            whitePlayerTime = lobbyGameDto.time,
        )

    /**
     * The position a move is judged on: the saved game's (GR-INTER-20,
     * EG-542), replayed from the current round's move rows.
     *
     * The board cache is written after a commit -- by [move] once the move's
     * row is saved, by a takeback once it commits -- and a write that fails
     * there is only logged, or is lost. Judged on the cache, the next move
     * whose ply number matched the row was played, and recorded, on a position
     * the row had left. The cache holds nothing the row does not, its SANs,
     * and replaying the row costs what replaying the cache did; so the row is
     * the board, and the cache is only compared with it. So is the game's SAN
     * record, which the rows outrank too: the move writes it again from them,
     * as [move] writes the cache.
     */
    private fun boardOf(game: Game): LichessGame {
        val moves = game.moves.sortedBy { it.number }
        val plies = moves.map { it.san }
        val recorded =
            game.sans
                .orEmpty()
                .split(" ")
                .filterNot(String::isEmpty)

        if (recorded != plies) boardMetrics.desync(game.id, BoardDesync.RECORD_DIVERGED, recorded, plies)

        val cached = cachedPlies(game.id)
        val desync = cached?.let { desyncOf(it, plies) }

        if (cached != null && desync != null) boardMetrics.desync(game.id, desync, cached, plies)

        return boardAfter(game, moves)
    }

    private fun cachedPlies(gameId: String): List<String>? =
        cacheManager
            .getCache(CACHE_LICHESS_GAMES)!!
            .get(gameId, LichessCacheEntry::class.java)
            ?.sans

    private fun desyncOf(
        cached: List<String>,
        plies: List<String?>,
    ): BoardDesync? =
        when {
            cached == plies -> null
            cached.size < plies.size && plies.take(cached.size) == cached -> BoardDesync.CACHE_BEHIND
            cached.size > plies.size && cached.take(plies.size) == plies -> BoardDesync.CACHE_AHEAD
            else -> BoardDesync.CACHE_DIVERGED
        }

    private fun getSideByNickname(
        game: Game,
        user: User,
    ): GameSide = if (game.whitePlayerNickname == user.nickname) GameSide.WHITE else GameSide.BLACK

    /**
     * Hand the opponent [GameLimitsProperties.addTimeSeconds] more on their clock.
     *
     * Always the opponent's clock, never your own — which is the whole safety
     * argument. The gesture can only help the other player, so there is no
     * exploit to design against and no need to gate it on whose move it is; the
     * cap below is only there so a client cannot send it in a loop.
     */
    private fun addTime(
        user: User,
        game: Game,
    ): Game {
        if (game.lobby.timeLimit != GameTimeLimit.LIMITED || !game.status.isInProgress) {
            throw GameException(
                StompErrorCode.UNABLE_TO_ADD_TIME,
                "Game has no running clock to credit",
                game.id,
            )
        }

        // A staked board takes no gift (GR-INTER-22): the clock is part of
        // what the two players put their money on.
        if (game.lobby.bet > BigDecimal.ZERO) {
            throw GameException(
                StompErrorCode.UNABLE_TO_ADD_TIME,
                "A staked game takes no gift of time",
                game.id,
            )
        }

        val giver = getSideByNickname(game, user)

        if (!claimAddTime(game, giver)) return game

        val target = giver.negate()
        val bonus = (gameLimits.addTimeSeconds * MILLIS_PER_SECOND).toInt()

        // The stored time is what was left as of the last move; the live figure
        // is derived from it by subtracting elapsed. Adding here therefore
        // survives every later recompute, for the side on move and the side
        // waiting alike.
        val credited =
            if (target == GameSide.WHITE) {
                game.copy(whitePlayerTime = game.whitePlayerTime + bonus)
            } else {
                game.copy(blackPlayerTime = game.blackPlayerTime + bonus)
            }

        // The deadline moves with the stored clock once the gift commits: the
        // save arms it from the row (EG-518), never inside this transaction.
        return credited
    }

    /**
     * Whether this player has any gifts left this round.
     *
     * Counted in Redis under the game's own key rather than a column, because it
     * is a rate limit on a gesture and not a fact about the game worth keeping.
     * A Redis that cannot answer lets the gift through: failing open costs at
     * most some extra seconds handed to an opponent, and failing closed would
     * silently break a working button.
     */
    private fun claimAddTime(
        game: Game,
        giver: GameSide,
    ): Boolean =
        try {
            val key = "$ADD_TIME_COUNT::${game.id}::${game.currentRoundNumber}::$giver"
            val used = redisTemplate.incrementInWindow(key, Duration.ofDays(1)) ?: return true

            used <= gameLimits.addTimeMaxPerPlayer
        } catch (e: Exception) {
            log.warn("Could not count added time for game {}: {}", game.id, e.message)

            true
        }

    private fun resign(
        user: User,
        game: Game,
    ): Game {
        // Any board under way, not PROGRESS alone: demanding PROGRESS refused
        // a player with an offer on the table, or one whose takeback had just
        // been granted, as GAME_NOT_STARTED — the wrong name for a game both
        // had been playing.
        if (game.status !in GameStatus.RESIGNABLE) {
            throw GameException(
                StompErrorCode.GAME_NOT_STARTED,
                "Game not in progress",
                game.id,
            )
        }

        val side = getSideByNickname(game, user)
        val winner = side.negate()

        return game
            .copy(
                status = GameStatus.RESIGN,
                // The offer falls with the board it was made on.
                offerNickname = null,
                conclusionReason = GameConclusionReason.RESIGNATION,
                winnerSide = winner,
                concludedBy = user.nickname,
            ).also { cleanUp(it) }
            .let { settleRating(it) }
    }

    /**
     * Records what a voided game settled for: both stakes back, no rake, now.
     *
     * Deliberately not [settleRating]. A cancelled game has no result — nothing
     * is rated, nobody is paid, and the two stakes were never a pot. Routing a
     * cancel through the settler would move Glicko-2 on a game that had no
     * outcome, ask MoneyService to pay a winner who does not exist, and announce
     * a stake won to nobody. The two paths share four columns and nothing else.
     *
     * They have to share those four, though, because they are where the result
     * screen's payout breakdown reads from: it bails out entirely on a null
     * stake, which is why an aborted game on real money has been showing the
     * player no statement at all while their money was in fact moved.
     *
     * [refunded] is what the ledger actually did, so "nothing has settled yet"
     * stays honest when enforcement is off.
     *
     * Casual games are left alone — writing a zero stake would file a row with
     * no money in it into every settled_at-bounded window.
     */
    private fun stampRefund(
        game: Game,
        refunded: Boolean,
    ): Game {
        val stake = game.lobby.bet

        if (stake <= BigDecimal.ZERO) return game

        return game.copy(
            stakeAmount = stake,
            rakeAmount = BigDecimal.ZERO.setScale(2),
            settled = refunded,
            settledAt = Date(),
        )
    }

    /**
     * Settles a finished round: its money on every board, and on a rated one
     * the Glicko-2 rating change, updating both players' per-(variant, speed)
     * ratings and accumulating the per-game deltas. Games missing a player are
     * left untouched.
     *
     * A casual board stakes nothing and is rated by nobody, but its creator
     * may have boosted it, and the boost is escrowed against the game: handed
     * back by a cancel or a void, the house's once the game is played. It used
     * to stop at the rating guard with the rest of the board, so the boost was
     * neither and stayed pending for good (EG-684).
     */
    private fun settleRating(game: Game): Game {
        val lobby = game.lobby
        val white = lobby.whitePlayer
        val black = lobby.blackPlayer

        if (white?.id == null || black?.id == null) {
            return game
        }

        // The guard above proved both ids non-null (User.id has an open getter, so
        // it cannot smart-cast).
        val whiteId = white.id!!
        val blackId = black.id!!
        val winnerUserId =
            when (game.winnerSide) {
                GameSide.WHITE -> whiteId
                GameSide.BLACK -> blackId
                null -> null
            }

        if (!lobby.isRated) {
            // At no stake the whole hold is beyond it, so a boost is all
            // commission and no wager moves; a board nobody boosted holds
            // nothing and writes nothing. The row stays a casual one, with no
            // stake and no settled_at, and an empty escrow -- the usual case
            // here -- is not worth the warning a staked board's is. Nothing
            // after this writes a users row, so none is locked first.
            val _ =
                moneyService.settle(
                    lobbyGameId = lobby.id,
                    stake = BigDecimal.ZERO,
                    whiteUserId = whiteId,
                    blackUserId = blackId,
                    winnerUserId = winnerUserId,
                )

            return game
        }

        val category =
            SpeedClassifier.categoryOf(
                lobby.variant,
                lobby.timeLimit,
                lobby.time,
                lobby.timeIncrement,
            )

        val scoreWhite =
            when (game.winnerSide) {
                GameSide.WHITE -> 1.0
                GameSide.BLACK -> 0.0
                null -> 0.5
            }

        val settlement = ratingService.settle(white, black, category, scoreWhite, game.id)

        val payout =
            moneyService.settle(
                lobbyGameId = lobby.id,
                stake = lobby.bet,
                whiteUserId = whiteId,
                blackUserId = blackId,
                winnerUserId = winnerUserId,
            )

        // Not over an empty escrow with enforcement on: the players would be told
        // money moved that the ledger never moved. The row still records the
        // arithmetic, with settled = false, which the result card states.
        if (payout.heldNothing) {
            log.warn("Game {} round {} settled over an empty escrow; no payout announced", game.id, game.currentRoundNumber)
        } else {
            publishStakeSettled(game, lobby.id, lobby.bet, payout, whiteId, blackId)
        }

        stampRoundRating(game, settlement)

        return game.copy(
            whiteRatingDelta = (game.whiteRatingDelta ?: 0) + settlement.whiteDelta,
            blackRatingDelta = (game.blackRatingDelta ?: 0) + settlement.blackDelta,
            stakeAmount = payout.stake,
            rakeAmount = payout.rake,
            settled = payout.settled,
            // Stamped here rather than left to updatedAt: this is the moment the
            // money moved, and updatedAt drifts with every later write.
            settledAt = Date(),
        )
    }

    /**
     * Takes the lock a rating settlement takes on [game]'s players
     * ([RatingService.lockPlayers]), for a path that moves their money before
     * it writes their users row. A settlement of either player locks the row
     * first and moves money after; in the other order the two could each hold
     * what the other wants next, and Postgres would fail one of them.
     */
    private fun lockPlayers(game: Game) {
        val players = listOfNotNull(game.lobby.whitePlayer, game.lobby.blackPlayer)

        if (players.isNotEmpty()) ratingService.lockPlayers(*players.toTypedArray())
    }

    /**
     * Records on the round itself what this board did to both ratings.
     *
     * The match row accumulates its deltas across every round, so it cannot
     * answer "what did THIS board cost me" — which is exactly the question the
     * head-to-head panel asks of each row. Captured here because it is
     * unrecoverable afterwards: Glicko-2 is path-dependent.
     *
     * `syncCurrentRound` mirrors the game onto the round on every save but does
     * not list these fields, so it will not overwrite them. A missing round row
     * is a no-op rather than a failure — a settled round has always been synced
     * at least once already, and losing a rating footnote is not worth failing
     * the settlement that carries the money.
     */
    private fun stampRoundRating(
        game: Game,
        settlement: RatingService.Settlement,
    ) {
        val round =
            gameRoundRepository.findByGameIdAndNumber(game.id, game.currentRoundNumber)
                ?: return

        round.whiteRatingDelta = settlement.whiteDelta
        round.blackRatingDelta = settlement.blackDelta
        round.whiteRatingAfter = settlement.whiteAfter
        round.blackRatingAfter = settlement.blackAfter

        gameRoundRepository.save(round)
    }

    /**
     * Tell both players their money moved.
     *
     * Only for a per-game stake: a tournament board carries none — the
     * tournament holds the pot and settles it once at the end — so publishing
     * here for an arena game would announce a payout of zero.
     *
     * Published regardless of [SettlementSummary.settled]. With `money.enforce`
     * off the ledger does not move but the arithmetic is identical, and the
     * result screen already shows that same breakdown; a notification that
     * stayed silent would disagree with the screen it links to.
     */
    private fun publishStakeSettled(
        game: Game,
        lobbyGameId: String,
        stake: BigDecimal,
        payout: SettlementSummary,
        whiteId: Long,
        blackId: Long,
    ) {
        if (stake <= BigDecimal.ZERO) return

        val winnerUserId =
            when (game.winnerSide) {
                GameSide.WHITE -> whiteId
                GameSide.BLACK -> blackId
                null -> null
            }

        eventPublisher.publishEvent(
            GameStakeSettledEvent(
                lobbyGameId = lobbyGameId,
                winnerUserId = winnerUserId,
                loserUserId = winnerUserId?.let { if (it == whiteId) blackId else whiteId },
                whiteUserId = whiteId,
                blackUserId = blackId,
                stake = payout.stake,
                rake = payout.rake,
                isDraw = winnerUserId == null,
                roundNumber = game.currentRoundNumber,
            ),
        )
    }

    private fun loadGame(gameId: String): Game =
        gameRepository
            .findById(gameId)
            .orElseThrow {
                GameException(
                    StompErrorCode.GAME_NOT_FOUND,
                    "Game not found",
                    gameId,
                )
            }

    private fun processOffer(
        interaction: StompGameInteractionDto,
        user: User,
        game: Game,
        gameStatus: GameStatus,
    ): Game =
        when (interaction.action) {
            GameAction.OFFER -> {
                if (!game.status.isInProgress) {
                    throw GameException(
                        StompErrorCode.GAME_NOT_STARTED,
                        "Game not in progress",
                        game.id,
                    )
                }

                if (game.offerNickname != null) {
                    throw GameException(
                        StompErrorCode.OFFER_ALREADY_SENT,
                        "Offer has been sent",
                        game.id,
                    )
                }

                game.copy(
                    offerNickname = user.nickname,
                    offerId = newOfferId(),
                    status = GameStatus.getStatus(interaction.action, interaction.interaction),
                )
            }

            GameAction.CONFIRM -> {
                if (game.status != gameStatus) {
                    throw GameException(
                        StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                        "Unable to confirm the offer",
                        game.id,
                    )
                }

                requireStandingOffer(interaction, game)

                if (game.offerNickname == user.nickname) {
                    throw GameException(
                        StompErrorCode.OFFER_SENT_TO_SELF,
                        "Offer has been sent to self",
                        game.id,
                    )
                }

                game.copy(
                    offerNickname = null,
                    rematchOffered = null,
                    status = GameStatus.PROGRESS,
                )
            }

            GameAction.CANCEL -> {
                // Declining resumes the board the offer was made on. A rematch
                // offer is declined through its own interaction; this branch
                // used to special-case one by rewriting the board's status to
                // FINISH — whatever ending it actually had.
                if (game.status != gameStatus || game.offerNickname == null) {
                    throw GameException(
                        StompErrorCode.UNABLE_TO_CANCEL_GAME,
                        "Game can't be canceled",
                        game.id,
                    )
                }

                requireStandingOffer(interaction, game)

                game.copy(
                    offerNickname = null,
                    status = GameStatus.PROGRESS,
                )
            }
        }

    /**
     * A rematch is a question about a finished board. Offering one mid-game, or
     * confirming an offer that outlived its round, would replace a board people
     * are still playing — without cleanUp, so its clock deadline would then time
     * out the new round.
     */
    private fun requireFinishedBoard(game: Game) {
        if (game.status in GameStatus.FINISHED) return

        throw GameException(
            StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
            "A rematch needs a finished board",
            game.id,
        )
    }

    /**
     * Stops one staked board being replayed without end.
     *
     * Rejected at the offer rather than at the confirm so the player who asks is
     * the one who hears about it, instead of their opponent's acceptance failing
     * for reasons they cannot see.
     *
     * Casual games are uncapped — the ceiling exists because an unlimited
     * rematch chain on a staked board is an unmetered channel between two
     * accounts, and because every count of "games played" in the system counts
     * lobby rows, so a long chain hides inside one.
     */
    private fun requireRematchAllowance(game: Game) {
        if (!antiCheat.enabled || !gameLimits.enabled) return
        if (game.lobby.bet <= BigDecimal.ZERO) return
        if (game.currentRoundNumber < gameLimits.maxStakedRounds) return

        // An existing code, chosen when the Flutter client's
        // `StompErrorCode.fromCode` still threw on codes it did not know. It
        // falls back to `unknown` now (bee41cff), so a new code is safe; this
        // one stays, since the message carries the reason.
        throw GameException(
            StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
            "This board has reached its rematch limit — start a new game",
            game.id,
        )
    }

    /**
     * Escrows both stakes of a staked board for the round a rematch opens
     * (EG-434, GR-SCORE-08). A rematch used to open the next round without
     * escrowing anything: the round was rated, its result card showed a payout
     * and no money moved — an abort of it even charged the cancel penalty
     * against an empty escrow.
     *
     * Both players are cleared to stake before either stake is taken (the one
     * who accepted first, so their own refusal is the one named), the last
     * round's escrow must be gone, and the stakes are then taken lowest user id
     * first, so two transactions over the same pair of balances lock them in
     * one order. Everything here runs inside [persistInteraction]'s transaction:
     * a refusal after the first reserve rolls it back with the rest.
     */
    private fun escrowStakes(
        game: Game,
        actor: User,
    ) {
        val bet = game.lobby.bet

        if (bet <= BigDecimal.ZERO) return

        val seats = listOfNotNull(game.lobby.whitePlayer, game.lobby.blackPlayer).sortedBy { it.id }

        requireMayStake(game, actor, seats.sortedByDescending { it.id == actor.id })

        // A platform fault, not the player's: settle() would book the leftover
        // as commission in the next round. Refused to the table, and loudly.
        if (moneyService.holdsEscrow(game.lobby.id)) {
            log.error("Game {} still holds escrow from an earlier round; staked rematch refused", game.id)

            throw GameException(
                StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                "This board still holds a stake from an earlier round",
                game.id,
            )
        }

        seats.forEach { seat ->
            refusingStake(game, actor, seat) { moneyService.reserve(seat, game.lobby.id, bet) }
        }
    }

    /**
     * Refuses a staked rematch that one of [players] may not stake on — the
     * checks a join runs ([LobbyService.requireMayStake]), the region aside:
     * a series keeps the admission of its first round (EG-491). Nothing on a
     * free board.
     */
    private fun requireMayStake(
        game: Game,
        actor: User,
        players: List<User>,
    ) {
        val bet = game.lobby.bet

        if (bet <= BigDecimal.ZERO) return

        players.forEach { player ->
            refusingStake(game, actor, player) { lobbyService.requireMayStake(player, bet) }
        }
    }

    /**
     * Turns a stake refusal into the rematch's refusal, for [actor] alone
     * (GR-INTER-16): their own reason when the stake is theirs, only "your
     * opponent cannot" when it is the other player's — whose balance and play
     * limits are not the actor's to learn. Only [ApiException]s: a stale write
     * or a deadlock is [refusingStaleState]'s.
     */
    private inline fun refusingStake(
        game: Game,
        actor: User,
        player: User,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: ApiException) {
            log.info("Staked rematch on game {} refused for user {}: {}", game.id, player.id, e.reason)

            throw if (player.id == actor.id) {
                GameException(
                    StompErrorCode.STAKE_REFUSED,
                    e.reason ?: "You cannot stake on this rematch right now",
                    game.id,
                    actor.id,
                )
            } else {
                GameException(
                    StompErrorCode.OPPONENT_STAKE_REFUSED,
                    "Your opponent cannot stake on this rematch right now",
                    game.id,
                    actor.id,
                )
            }
        }
    }

    /**
     * An arena board is one pairing of a tournament, and is not rematched
     * (GR-ROUND-09). The arena pairs both players again within a second, and
     * `TournamentResultService` counts a pairing once — a rematch on its board
     * would be a rated game outside the tournament, played while each player
     * sits at their next arena board. Declining an offer that stood before
     * this rule is still allowed: CANCEL does not ask.
     */
    private fun requireNotArena(game: Game) {
        if (game.lobby.type != GameType.TOURNAMENT) return

        throw GameException(
            StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
            "An arena board is not rematched — the arena pairs you again",
            game.id,
        )
    }

    /**
     * A Full rematch opens no second Full seat (GR-PRES-18, EG-639). The
     * board's round has ended, so it holds no seat of its own; without this a
     * player could sit down at a new Full table and then confirm an old
     * opponent's rematch, and one "Stop sharing" would lapse two games.
     *
     * Each of [players] goes through the lobby's own rule, which asks, takes
     * that player's claim and asks again ([LobbyService.requireFullSeatFree]),
     * lowest user id first, so two transactions over one pair queue on the
     * claims in one order. Called before any stake moves; an Off board asks
     * nobody.
     *
     * The refusal goes to [actor] alone, on the code the client already
     * shows the message of: their own reason when the seat is theirs, and
     * only "another Full table" when it is the opponent's, which says no more
     * about them than [StompErrorCode.OPPONENT_STAKE_REFUSED] does.
     *
     * Under the claims the board itself may have moved on: the Accept has no
     * debounce, and a second copy of a CONFIRM that read the board before the
     * first one committed waits on its claims, then finds both players seated
     * at the round the first one opened. That is this board replaced, not
     * another table, and it is refused as the version-checked save would have
     * refused it ([refusingStaleState]).
     */
    private fun requireFullSeatsFree(
        game: Game,
        actor: User,
        players: List<User>,
    ) {
        if (!game.lobby.recordable) return

        players.sortedBy { it.id }.forEach { player ->
            try {
                lobbyService.requireFullSeatFree(player)
            } catch (e: CodedApiException) {
                if (e.code != ApiErrorCode.FULL_TABLE_HELD) throw e

                if (gameRepository.findVersionById(game.id) != game.version) {
                    throw OptimisticLockException("Game ${game.id} was replaced while its rematch waited for the Full-seat claims")
                }

                log.info("Full rematch on game {} refused: user {} holds another Full seat", game.id, player.id)

                throw GameException(
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                    if (player.id == actor.id) {
                        "You already have a Full table — finish or cancel it first"
                    } else {
                        "Your opponent is at another Full table right now"
                    },
                    game.id,
                    actor.id,
                )
            }
        }
    }

    private fun processRematchOffer(
        interaction: StompGameInteractionDto,
        user: User,
        game: Game,
    ): Game =
        when (interaction.action) {
            GameAction.OFFER -> {
                requireFinishedBoard(game)
                requireNotArena(game)

                // `rematchOffered`, not `offerNickname`: a finished board carries
                // only a rematch offer, and a draw or takeback offer that was on
                // the table when the game ended leaves its name on the row —
                // read as an offer already standing, it made a rematch impossible.
                if (game.rematchOffered == true) {
                    throw GameException(
                        StompErrorCode.OFFER_ALREADY_SENT,
                        "Offer has been sent",
                        game.id,
                    )
                }

                requireRematchAllowance(game)

                // Asked at the offer, like the rematch cap, so the player who
                // asks is the one who hears it. Only the offerer: the other
                // player is asked when they answer.
                requireFullSeatsFree(game, actor = user, players = listOf(user))
                requireMayStake(game, actor = user, players = listOf(user))

                game.copy(
                    offerNickname = user.nickname,
                    offerId = newOfferId(),
                    rematchOffered = true,
                )
            }

            GameAction.CONFIRM -> {
                // `== true`, not `!= false`: starting a round clears the flag to
                // null, and the client's Accept has no debounce — a second CONFIRM
                // arriving before the START frame used to open round 3 over an
                // empty round 2.
                if (game.rematchOffered != true) {
                    throw GameException(
                        StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                        "Unable to confirm the offer",
                        game.id,
                    )
                }

                requireStandingOffer(interaction, game)

                requireFinishedBoard(game)
                requireNotArena(game)

                if (game.offerNickname == user.nickname) {
                    throw GameException(
                        StompErrorCode.OFFER_SENT_TO_SELF,
                        "Offer has been sent to self",
                        game.id,
                    )
                }

                // Both seats, before any stake moves (GR-PRES-18).
                requireFullSeatsFree(
                    game,
                    actor = user,
                    players = listOfNotNull(game.lobby.whitePlayer, game.lobby.blackPlayer),
                )

                // After every refusal a second delivery could meet: a repeated
                // CONFIRM is refused above without touching money (GR-INTER-08).
                escrowStakes(game, actor = user)

                game.copy(
                    offerNickname = null,
                    rematchOffered = false,
                )
            }

            GameAction.CANCEL -> {
                // A draw or takeback offer on a live board also sets
                // offerNickname; declining a rematch must not consume it.
                if (game.rematchOffered != true || game.offerNickname == null) {
                    throw GameException(
                        StompErrorCode.UNABLE_TO_CANCEL_GAME,
                        "Game can't be canceled",
                        game.id,
                    )
                }

                requireStandingOffer(interaction, game)

                game.copy(
                    offerNickname = null,
                    rematchOffered = false,
                )
            }
        }

    /**
     * A granted takeback takes back the last ply of the row this transaction
     * read -- in the record, on the board and on the clocks -- however soon it
     * comes after that ply (GR-INTER-19). Everything comes from that row: the
     * plies by number, the position replayed from them, the clocks of the ply
     * kept. The board cache is not read: it is written after a commit, so a
     * takeback right after a move can find it a ply behind the row, or a ply
     * ahead, and undoing its last ply took back the wrong one (EG-539). It is
     * written from the row once the takeback commits, as [move] does.
     */
    private fun revertMove(
        interaction: StompGameInteractionDto,
        user: User,
        game: Game,
    ): Game {
        // A staked board has no takeback to ask for (GR-INTER-22). Only the
        // asking is refused: no request can be standing on such a board, so
        // there is nothing to answer.
        if (interaction.action == GameAction.OFFER && game.lobby.bet > BigDecimal.ZERO) {
            throw GameException(
                StompErrorCode.UNABLE_TO_REVERT_MOVE,
                "A staked game has no takeback",
                game.id,
            )
        }

        return revertMoveOn(interaction, user, game)
    }

    private fun revertMoveOn(
        interaction: StompGameInteractionDto,
        user: User,
        game: Game,
    ): Game =
        processOffer(interaction, user, game, GameStatus.OFFER_REVERT_MOVE).let { processedGame ->
            if (interaction.action == GameAction.CONFIRM) {
                val moves = processedGame.moves.sortedBy { it.number }

                if (moves.isEmpty()) {
                    throw GameException(
                        StompErrorCode.UNABLE_TO_REVERT_MOVE,
                        "Unable to revert move",
                        processedGame.id,
                    )
                }

                val movesNoLast = moves.dropLast(1)
                val gameMove = movesNoLast.lastOrNull()
                val lichessGame = boardAfter(processedGame, movesNoLast)
                val currentSide = lichessMapper.mapToGameSide(lichessGame.currentColor)

                // A takeback that rolls back leaves the cache on the position
                // the row still holds.
                afterCommit { updateLichessGamesCache(processedGame, lichessGame) }

                processedGame
                    .copy(
                        blackPlayerTime = gameMove?.blackPlayerTime ?: processedGame.lobby.time,
                        currentSide = currentSide,
                        fen = lichessGame.fen,
                        halfMoves = lichessGame.ply,
                        fullMoves = lichessGame.fullMoveNumber,
                        // The row must rebuild the board on its own once the
                        // cache is cold; a record one ply ahead of the moves
                        // put the wrong side on move after a takeback.
                        sans = lichessGame.sans.joinToString(" ").ifEmpty { null },
                        allMoves =
                            processedGame.allMoves.filterNot {
                                it.roundNumber == processedGame.currentRoundNumber &&
                                    it.number > (gameMove?.number ?: 0)
                            },
                        status = GameStatus.REVERT_MOVE,
                        whitePlayerTime = gameMove?.whitePlayerTime ?: processedGame.lobby.time,
                        // Taken back to before both sides had moved: the side
                        // to move has its first move to make again, and the
                        // whole window for it.
                        firstMoveDeadline =
                            firstMoveDeadlineFrom(processedGame.lobby, System.currentTimeMillis())
                                .takeIf { movesNoLast.size < 2 },
                    )
            } else {
                processedGame
            }
        }

    /**
     * The position after [moves] of [game]'s current round, from where the
     * round started. For every variant but Chess960 that is the variant's own
     * start, and the plies are replayed by the SAN each row was played as. A
     * Chess960 round starts from the back rank drawn for it, which the wrapper
     * cannot know -- `Game(Chess960)` draws another on every build -- so it is
     * replayed from the round's recorded start, square to square, as it was
     * played.
     *
     * Never a guess: the wrapper answers a SAN list that does not replay with
     * the start position, at ply 0 and without a word. A board short of the
     * row's plies, or a Chess960 round with no recorded start, refuses the
     * command instead.
     */
    private fun boardAfter(
        game: Game,
        moves: List<GameMove>,
    ): LichessGame {
        val variant = lichessMapper.mapToLichessVariant(game.lobby.variant)
        val board =
            try {
                if (game.lobby.variant == GameVariant.CHESS_960) {
                    val start =
                        roundStart(game)
                            ?: throw IllegalStateException("round ${game.currentRoundNumber} recorded no start position")

                    LichessGame.create(variant, start).also { board -> moves.forEach { board.play(it) } }
                } else {
                    LichessGame.create(variant, moves.map { requireNotNull(it.san) { "ply ${it.number} has no SAN" } })
                }
            } catch (e: RuntimeException) {
                refuseUnreplayable(game, moves.size, e.message)
            }

        if (board.ply != moves.size) refuseUnreplayable(game, moves.size, "the replay stopped at ply ${board.ply}")

        return board
    }

    /**
     * Where the current round started: the round's recorded start, or, before
     * a ply is on it, the game's own position.
     */
    private fun roundStart(game: Game): String? =
        gameRoundRepository.findByGameIdAndNumber(game.id, game.currentRoundNumber)?.startFen
            ?: game.fen.takeIf { game.halfMoves == 0 }

    private fun refuseUnreplayable(
        game: Game,
        plies: Int,
        cause: String?,
    ): Nothing {
        boardMetrics.unreplayable(game.id, plies, cause)

        throw GameException(
            StompErrorCode.BOARD_NOT_REPLAYABLE,
            "The saved game's moves do not replay into a board",
            game.id,
        )
    }

    private fun updateLichessGamesCache(
        game: Game,
        lichessGame: LichessGame,
    ) {
        val entry =
            LichessCacheEntry(
                variant = lichessMapper.mapToLichessVariant(game.lobby.variant),
                sans = lichessGame.sans,
            )

        cacheManager.getCache(CACHE_LICHESS_GAMES)!!.put(game.id, entry)

        val ttl =
            if (game.timeLimit == GameTimeLimit.LIMITED) {
                (
                    max(
                        game.whitePlayerTime.toDouble(),
                        game.blackPlayerTime.toDouble(),
                    ) / 1000 + Duration.ofSeconds(300).toSeconds()
                ).toLong()
            } else {
                Duration.ofDays(1).toSeconds()
            }

        redisTemplate.expire(CACHE_LICHESS_GAMES + "::" + game.id, ttl, TimeUnit.SECONDS)
    }

    /**
     * Puts [game]'s move clock in Redis as this saved row has it (EG-518): the
     * side on move, out of time at [clockDeadline], written with the row's
     * version so an older write never lands over it; disarmed when no clock
     * runs. [sweepAt] is when the sweep looks, later than the deadline only by
     * the wall's time (EG-505), which the deadline itself never carries.
     *
     * Redis failing here fails nothing: the commit is done, and the reconcile
     * ([reconcileClocks]) arms the clock again within seconds.
     */
    private fun armClock(
        game: Game,
        sweepAt: Long? = null,
    ) {
        if (game.lobby.timeLimit != GameTimeLimit.LIMITED) return

        val onMove = game.currentSide
        val deadline = onMove?.let { clockDeadline(game, it) }

        try {
            if (onMove == null || deadline == null) {
                clockIndex.disarm(game.id, game.version)
            } else {
                clockIndex.arm(game.id, game.version, onMove, deadline, sweepAt ?: deadline)
            }
        } catch (e: Exception) {
            log.warn("Game {}: its clock could not be written to Redis; the reconcile arms it again: {}", game.id, e.toString())
        }
    }

    /**
     * [side]'s clock once its move is made: [timeLeft], exactly what the move
     * read and judged the flag on ([clockLeft]), plus the increment. Null
     * while no clock runs: nothing is charged.
     */
    private fun updatePlayerTimes(
        game: Game,
        side: GameSide,
        timeLeft: Long?,
    ): Game {
        if (timeLeft == null) return game

        val credited = (timeLeft + game.lobby.timeIncrement).toInt()

        return if (side == GameSide.WHITE) {
            game.copy(
                whitePlayerTime = credited,
            )
        } else {
            game.copy(
                blackPlayerTime = credited,
            )
        }
    }

    /**
     * What [side] has left on its clock at [at]: the time stored on the last
     * ply, less the time since it, less the wall's -- the wall's time, and the
     * grace after it, is nobody's thinking time (EG-505). The sweep and the
     * frames read the clock alike, so a move, a frame and the sweep agree on
     * when a flag falls. Null while no clock runs ([clockDeadline]).
     */
    private fun clockLeft(
        game: Game,
        side: GameSide,
        at: Long,
    ): Long? {
        val deadline = clockDeadline(game, side) ?: return null
        val lastMoveAt = game.lastMove!!.time

        return deadline + maintenanceState.frozenMs(lastMoveAt, at) - at
    }

    /**
     * When [side]'s clock runs out, the wall left aside: the moment of the
     * last ply plus the time stored on it -- after a takeback, the ply taken
     * back to, so the time spent on the move undone is not given back
     * (EG-518, the owner's decision of 2026-10-08). Null while no clock runs:
     * no time limit, the round over or not under way, or fewer than two plies
     * in it (GR-CLOCK-01); the first moves have their own deadline (EG-492).
     */
    private fun clockDeadline(
        game: Game,
        side: GameSide,
    ): Long? {
        if (game.lobby.timeLimit != GameTimeLimit.LIMITED ||
            !game.status.isInProgress ||
            game.status == GameStatus.START ||
            game.moves.size < 2
        ) {
            return null
        }

        return game.lastMove!!.time + clockOf(game, side)
    }

    /** The time stored for [side], as of the last ply. */
    private fun clockOf(
        game: Game,
        side: GameSide,
    ): Int = if (side == GameSide.WHITE) game.whitePlayerTime else game.blackPlayerTime

    private fun computeVideoOffsetMs(
        game: Game,
        moveTimeMs: Long,
    ): Long? =
        gameRoundRepository
            .findByGameIdAndNumber(game.id, game.currentRoundNumber)
            ?.recordingStartedAt
            ?.let { (moveTimeMs - it.toEpochMilli()).coerceAtLeast(0L) }

    private fun syncCurrentRound(game: Game) {
        val round =
            gameRoundRepository.findByGameIdAndNumber(game.id, game.currentRoundNumber)
                ?: GameRound(
                    game = game,
                    number = game.currentRoundNumber,
                    status = game.status,
                    // Only while it is still the start. A round row first
                    // written after a move has been played cannot recover the
                    // position it began from, and guessing the standard array
                    // would be wrong for exactly the variant that needs this.
                    startFen = game.fen.takeIf { game.halfMoves == 0 },
                )

        // Seated once, as the round is played: the next rematch swaps the
        // game's seats, never this round's (EG-501). A row an older build wrote
        // during a deploy is seated by the first save that reaches it.
        val now = game.seats

        round.whitePlayerId = round.whitePlayerId ?: now.whitePlayerId
        round.blackPlayerId = round.blackPlayerId ?: now.blackPlayerId
        round.whitePlayerNickname = round.whitePlayerNickname ?: now.whiteNickname
        round.blackPlayerNickname = round.blackPlayerNickname ?: now.blackNickname

        round.fen = game.fen
        round.sans = game.sans
        round.halfMoves = game.halfMoves
        round.fullMoves = game.fullMoves
        round.whitePlayerTime = game.whitePlayerTime
        round.blackPlayerTime = game.blackPlayerTime
        round.status = game.status
        round.currentSide = game.currentSide
        round.winnerSide = game.winnerSide
        // Not the evaluation, the recording start or a verdict's mark: they
        // arrive from outside this transaction, each by its own targeted
        // update, and are not updatable through the entity (EG-519). A round
        // this save read before one of them committed would write it back as
        // it was; the game's evaluation, copied here, could be older still.
        round.concludedBy = game.concludedBy
        round.conclusionReason = game.conclusionReason

        // What the round settled for, copied when it settles and never cleared:
        // the rematch that opens the next round empties the game's columns, and
        // this round's record has to outlive that (GR-SCORE-09). A save with
        // nothing settled — a later sweep, a cleared offer — leaves it as it is.
        if (game.settledAt != null) {
            round.stakeAmount = game.stakeAmount
            round.rakeAmount = game.rakeAmount
            round.settled = game.settled
            round.settledAt = game.settledAt
        }

        if (!game.status.isInProgress) {
            round.endedAt = round.endedAt ?: Instant.now()
        }

        gameRoundRepository.save(round)
    }

    private fun mapRound(
        game: Game,
        round: GameRound,
    ): GameRoundDto =
        GameRoundDto(
            number = round.number,
            status = round.status,
            fen = round.fen,
            winnerSide = round.winnerSide,
            conclusionReason = round.conclusionReason,
            concludedBy = round.concludedBy,
            whitePlayerNickname = round.seats.whiteNickname,
            blackPlayerNickname = round.seats.blackNickname,
            annulled = round.annulledByCaseId != null,
            moves =
                game.allMoves
                    .filter { it.roundNumber == round.number }
                    .sortedBy { it.number }
                    .map(gameMoveMapper::mapToStompDto),
            recordingStartedAt = round.recordingStartedAt?.toEpochMilli(),
            evaluation =
                com.playchess2earn.chess.shared.chess.positionEvaluationDto(
                    cp = round.evaluationCp,
                    mate = round.evaluationMate,
                    depth = round.evaluationDepth,
                    bestMove = round.evaluationBestMove,
                    engine = round.evaluationEngine,
                ),
        )

    private fun publishEvaluationEvent(
        game: Game,
        moveNumber: Int?,
    ) {
        val fen = game.fen ?: return

        // No engine runs during live play of a bot's game (EG-882): the bot's
        // own moves are the engine's work there, and the showcase must not
        // double it.
        if (game.hasBot) return

        eventPublisher.publishEvent(
            EvaluatePositionEvent(
                gameId = game.id,
                roundNumber = game.currentRoundNumber,
                moveNumber = moveNumber,
                fen = fen,
                variant = game.lobby.variant,
            ),
        )
    }

    private fun validateMove(
        game: Game,
        lichessGame: LichessGame,
        from: Int,
        to: Int,
    ) {
        val hasValidMove = lichessGame.isMoveLegal(from, to)

        if (!hasValidMove) {
            throw GameException(
                StompErrorCode.MOVE_NOT_VALID,
                "Move is illegal",
                game.id,
            )
        }
    }

    private fun validateMove(
        game: Game,
        lichessGame: LichessGame,
        from: Int,
        to: Int,
        promotion: Char,
    ) {
        val hasValidMove = lichessGame.isMoveLegal(from, to, promotion)

        if (!hasValidMove) {
            throw GameException(
                StompErrorCode.MOVE_NOT_VALID,
                "Move is illegal",
                game.id,
            )
        }
    }

    companion object {
        private const val CACHE_GAME_TIMERS = "timers_cache"
        private const val CACHE_GAMES = "games_cache"
        private const val CACHE_LICHESS_GAMES = "lichess_cache"
        private const val TOPIC_GAME_ID = "/topic/game/%s"

        // Per-game timeout-processing lock. Distinct prefix so it is NOT matched
        // by the deadline scan.
        private const val TIMER_CHECK_LOCK = "timer_check_lock"

        // How long each sweep's claim stands (EG-516 for the timer, EG-504 for
        // the disconnect and first-move ones). It only has to outlast the
        // moment between the sweep's commit and the cleanup of what it
        // settled, and while a dead holder's claim stands, nobody judges the
        // board. The row's version refuses a second settlement anyway.
        private const val TIMER_CLAIM_TTL_SECONDS = 5L

        /** Half-moves without a capture or a pawn move that make a draw automatic. */
        private const val FIFTY_MOVE_PLIES = 100

        /** What a drop's UCI has and a move's never does. */
        private const val DROP_MARKER = '@'

        /** A drop as scalachess writes it: the role in upper case, `@`, the square. */
        private val DROP_UCI = Regex("([PNBRQ])@([a-h][1-8])")

        private const val MILLIS_PER_SECOND = 1_000L

        /** Redis key prefix counting how much time each side has given away. */
        private const val ADD_TIME_COUNT = "game_add_time"

        // The same, for the disconnect grace window. Its own prefix so a game can
        // be claimed independently by each of the two deadline sweeps.
        private const val DISCONNECT_CHECK_LOCK = "disconnect_check_lock"

        // The same, for a capture lapse (GR-PRES-17): its own prefix, so the
        // capture sweep claims a game apart from the disconnect sweep.
        private const val CAPTURE_CHECK_LOCK = "capture_check_lock"

        // The same, for the first-move deadline: a third prefix, so each of the
        // three sweeps claims a game on its own.
        private const val FIRST_MOVE_CHECK_LOCK = "first_move_check_lock"

        // ZSET index of first-move deadlines, member = gameId, score = epoch ms:
        // kept in step with `games.first_move_deadline` by saveGame, swept by
        // GameSchedule.
        const val FIRST_MOVE_DEADLINES = "game_first_move_deadlines"

        // ZSET index of game timeout deadlines: member = gameId, score = epoch ms.
        // Scanned with ZRANGEBYSCORE instead of KEYS so cost scales with the
        // number of *due* timers, not the number of running games.
        const val TIMER_DEADLINES = "game_timer_deadlines"
    }
}

/**
 * Two copies of one move in flight both compute the same (game, round, number)
 * for their row, and the second insert hits the `moves` primary key — Postgres
 * names it `moves_pkey` — before the games row's version is ever compared. The
 * flush that raises it is the EntityManager's own, so it arrives as Hibernate's
 * [ConstraintViolationException] under a [PersistenceException]; through a
 * repository proxy it would come Spring-translated instead. Either way the
 * constraint's name is the tell.
 */
internal fun Throwable.isCollidingMoveRow(): Boolean =
    generateSequence(this) { it.cause }
        .take(MAX_CAUSE_DEPTH)
        .filterIsInstance<ConstraintViolationException>()
        .any { it.constraintName?.contains(MOVES_TABLE) == true }

private const val MOVES_TABLE = "moves"
private const val MAX_CAUSE_DEPTH = 10
