package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.MatchmakingPairingDto
import com.playchess2earn.chess.lobby.dto.MatchmakingPhase
import com.playchess2earn.chess.lobby.dto.MatchmakingPoolStatsDto
import com.playchess2earn.chess.lobby.dto.MatchmakingSearchDto
import com.playchess2earn.chess.lobby.dto.MatchmakingStateDto
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapper
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.isBot
import com.playchess2earn.chess.user.isService
import org.redisson.api.RedissonClient
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Automatic pairing: the "Searching for an opponent…" → "Opponent found" →
 * "Stake escrowed" flow.
 *
 * The shape of it, and why:
 *
 * - **A seek costs nothing.** Entering the queue moves no money; only a
 *   confirmed pairing does. The screens say so, and it is also the only way a
 *   player can sit in a queue for ten minutes without their balance being
 *   hostage to it.
 * - **A pairing is proposed, not imposed.** Both sides see who they drew and
 *   confirm the stake. That confirmation is where the escrow is taken, per
 *   player, under [MoneyService.REF_MATCHMAKING].
 * - **Nothing is persisted until both confirmed.** The lobby row is created once
 *   — already ACCEPTED, both seats filled — and the escrow moves onto it in the
 *   same transaction. A declined or abandoned pairing therefore leaves no row,
 *   no stranded stake and nothing for a sweeper to reconcile. It is also why the
 *   whole feature needs no migration.
 *
 * Everything ends at `LobbyGameReadyToStartEvent`, the one seam a game start
 * hangs off, rather than a second "a game started" path.
 *
 * This class owns the protocol — who may do what, and who gets told.
 * [MatchmakingSettlement] owns the moments money moves.
 */
@Service
class MatchmakingService(
    private val queue: MatchmakingQueueService,
    private val store: MatchmakingStore,
    private val settlement: MatchmakingSettlement,
    private val moneyService: MoneyService,
    private val moneyProperties: MoneyProperties,
    private val properties: MatchmakingProperties,
    private val userRatingRepository: UserRatingRepository,
    private val userRepository: UserRepository,
    private val userMapper: UserMapper,
    private val accountLockProvider: AccountLockProvider,
    private val recordingPolicy: RecordingPolicy,
    private val geoGuard: GeoGuard,
    private val responsibleGuard: ResponsibleGuard,
    private val fullSeats: FullSeatGuard,
    private val antiCheat: AntiCheatProperties,
    private val eventPublisher: ApplicationEventPublisher,
    private val redissonClient: RedissonClient,
) {
    /**
     * Puts [user] into the queue for [search], or pairs them with whoever is
     * already waiting there.
     *
     * Idempotent: a client that resends the request — a double click, a reload
     * mid-flight — gets its existing state back rather than a second seek.
     *
     * A Full search is a Full seat (GR-PRES-18, EG-639): refused with 409
     * FULL_TABLE_HELD while the player holds another, asked before any lock
     * and again under the player's own claim ([FullSeatGuard]), and before the
     * money check. Full meets only Full, because recordability is in the pool
     * key; the screen declaration is not, and rides on the seek into the seat.
     *
     * Transactional only so the claim has something to hold it: the
     * transaction ends once the seek is in Redis and this returns. The pushes
     * already wait for a commit, so nothing a player sees changes. The claim is
     * a database lock taken before the queue's pool lock, and no path takes
     * them the other way round.
     */
    @Transactional
    fun startSearch(
        user: User,
        search: MatchmakingSearchDto,
    ): MatchmakingStateDto {
        requireUnlocked(user)

        // The deploy canary's players are hidden from every public list; a
        // pairing with a real player would be a game that player cannot find.
        if (user.isService) {
            throw ApiException(HttpStatus.BAD_REQUEST, LobbyService.SERVICE_ACCOUNTS_ONLY)
        }

        // A bot (EG-882) is offered to a player the pool found nobody for; it
        // is never in the pool itself.
        if (user.isBot) {
            throw ApiException(HttpStatus.BAD_REQUEST, LobbyService.BOTS_PLAY_FROM_THE_BOT_PAGE)
        }

        geoGuard.requireStakesAllowed(search.bet)
        // Only the search. `accept` is deliberately left unguarded, for the
        // reason GeoGuard.currentDecision spells out: refusing there would
        // strand two paired players with their money already reserved.
        responsibleGuard.requireStakeAllowed(user.id, search.bet)
        recordingPolicy.requireRecordingFor(search.bet, search.recordable)

        val userId = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Sign in to play")

        runningState(userId)?.let { return it }

        if (search.recordable) {
            try {
                fullSeats.requireNoneHeld(userId)
            } catch (held: CodedApiException) {
                // The Full seat found may be this request's twin — the other
                // half of a double click, queued since the look above. That
                // search is the answer, not the refusal.
                runningState(userId)?.let { return it }

                throw held
            }

            fullSeats.claim(userId)

            // A twin that held the claim before us has queued by now.
            runningState(userId)?.let { return it }

            fullSeats.requireNoneHeld(userId)
        }

        if (!moneyService.hasMoneyOnBalance(user, search.bet)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money")
        }

        val criteria = search.toCriteria()
        val seek =
            MatchmakingSeek(
                id = UUID.randomUUID().toString(),
                userId = userId,
                rating = ratingOf(userId, criteria),
                criteria = criteria,
                queuedAtEpochMs = Instant.now().toEpochMilli(),
            )

        val partner =
            queue.withOpenSeek(
                pool = criteria.pool,
                rating = seek.rating,
                band = properties.ratingBand,
                accepts = { open -> isEligible(open, seek) },
            ) { open ->
                if (open == null) {
                    store.saveSeek(seek, properties.seekTtl)

                    MatchmakingSeatOutcome(openedSeekId = seek.id)
                } else {
                    MatchmakingSeatOutcome(value = store.seek(open.seekId), claimedSeekId = open.seekId)
                }
            }

        // A pool the engine could not lock is busy, not empty. Rather than drop
        // the request, park the seeker — the next arrival pairs with them.
        if (partner == null) {
            if (store.seekOfUser(userId) == null) {
                store.saveSeek(seek, properties.seekTtl)
                queue.reopen(criteria.pool, seek.id, seek.rating)
            }

            return searchingState(seek)
        }

        store.deleteSeek(partner)

        return propose(seek, partner, userId)
    }

    /**
     * Withdraws [user] from the queue. Silent when they were not searching.
     *
     * A cancel is a judgement about the search; [decline] is a judgement about
     * the pairing, and so it deliberately puts BOTH players back in the pool.
     * Unwinding an offer that way is right — the opponent said nothing and
     * should keep searching — but the caller's own seek, which the unwind just
     * re-saved, has to come straight back out again.
     *
     * Without that second half this returned through decline and skipped the
     * withdrawal below, so a player who pressed "cancel" walked away from the
     * screen while the server went on matching them against people they would
     * never see. Each of those offers expired, was unwound, and re-queued them:
     * a permanent ghost in the pool.
     */
    fun cancelSearch(user: User): MatchmakingStateDto {
        val userId = user.id ?: return idleState()

        store.pairingOfUser(userId)?.let { decline(user, it.id) }

        store.seekOfUser(userId)?.let {
            queue.withdraw(it.criteria.pool, it.id)
            store.deleteSeek(it)
        }

        return idleState()
    }

    /** Where the caller stands, for a client restoring after a reload. */
    fun currentState(user: User): MatchmakingStateDto {
        val userId = user.id ?: return idleState()

        store.pairingOfUser(userId)?.let { return stateOf(userId, it) }
        store.seekOfUser(userId)?.let { return searchingState(it) }

        return idleState()
    }

    /**
     * Confirms [user]'s half of a pairing, escrowing their stake.
     *
     * Under the pairing lock, because two players confirming at the same instant
     * on two nodes must not both read "the other side hasn't confirmed" and both
     * decide not to start the game.
     */
    fun accept(
        user: User,
        pairingId: String,
    ): MatchmakingStateDto {
        requireUnlocked(user)

        val userId = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Sign in to play")

        return withPairing(pairingId) {
            val pairing = requireMembership(pairingId, userId)

            if (pairing.acceptedBy(userId)) {
                return@withPairing stateOf(userId, pairing)
            }

            if (Instant.now().toEpochMilli() > pairing.expiresAtEpochMs) {
                throw ApiException(HttpStatus.GONE, "The match offer expired")
            }

            moneyService.reserve(user, MoneyService.REF_MATCHMAKING, pairingId, pairing.seekOf(userId).criteria.bet)

            val accepted = pairing.withAcceptance(userId)

            if (!accepted.bothAccepted) {
                store.savePairing(accepted, properties.proposalTimeout.plus(PAIRING_TTL_SLACK))
                publish(accepted)

                return@withPairing stateOf(userId, accepted)
            }

            val gameId = settlement.start(accepted)

            publishMatched(accepted, gameId)

            matchedState(gameId)
        }
    }

    /**
     * Withdraws [user] from a pairing. Refunds both sides and returns both to the
     * queue — see [MatchmakingSettlement.unwind].
     */
    fun decline(
        user: User,
        pairingId: String,
    ): MatchmakingStateDto {
        val userId = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Sign in to play")

        withPairing(pairingId) {
            val pairing = store.pairing(pairingId) ?: return@withPairing

            if (!pairing.includes(userId)) {
                throw ApiException(HttpStatus.FORBIDDEN, "Not your match offer")
            }

            settlement.unwind(pairing)
            publishSearching(pairing)
        }

        return store.seekOfUser(userId)?.let { searchingState(it) } ?: idleState()
    }

    /**
     * Refunds and re-queues every pairing whose confirmation window has run out.
     *
     * Driven by a tick rather than by key expiry, because a key that quietly
     * disappears refunds nobody.
     */
    fun expireStalePairings() {
        val now = Instant.now()

        store.expiredPairings(now).forEach { pairingId ->
            if (!store.claimExpiry(pairingId)) return@forEach

            withPairing(pairingId) {
                val pairing = store.pairing(pairingId) ?: return@withPairing

                if (pairing.expiresAtEpochMs > now.toEpochMilli()) return@withPairing

                settlement.unwind(pairing)
                publishSearching(pairing)
            }
        }
    }

    /**
     * Liquidity of one pool, for the line under the spinner. Callable without
     * holding a seek, so the create-game form can show it before the player
     * commits to anything.
     */
    fun poolStats(search: MatchmakingSearchDto): MatchmakingPoolStatsDto = poolStats(search.toCriteria())

    private fun poolStats(criteria: MatchmakingCriteria) =
        MatchmakingPoolStatsDto(
            searching = queue.waitingCount(criteria.pool),
            averageWaitSeconds = queue.averageWaitSeconds(criteria.pool),
        )

    private fun propose(
        arrival: MatchmakingSeek,
        waiting: MatchmakingSeek,
        forUserId: Long,
    ): MatchmakingStateDto {
        val (white, black) = assignSides(waiting, arrival)

        val pairing =
            MatchmakingPairing(
                id = UUID.randomUUID().toString(),
                white = white,
                black = black,
                expiresAtEpochMs = Instant.now().plus(properties.proposalTimeout).toEpochMilli(),
            )

        store.savePairing(pairing, properties.proposalTimeout.plus(PAIRING_TTL_SLACK))
        publish(pairing)

        return stateOf(forUserId, pairing)
    }

    /**
     * Seats the two seeks.
     *
     * A colour preference is honoured when only one player asked for that colour;
     * when both want the same one — or neither cares — it is a coin flip. This is
     * why [MatchmakingCriteria.pool] ignores `side`: treating a preference as a
     * constraint would split every pool three ways and lengthen every wait, for a
     * request the pairing can usually satisfy anyway.
     */
    internal fun assignSides(
        a: MatchmakingSeek,
        b: MatchmakingSeek,
    ): Pair<MatchmakingSeek, MatchmakingSeek> {
        val wantsWhiteA = a.criteria.side == GameSideSelection.WHITE
        val wantsWhiteB = b.criteria.side == GameSideSelection.WHITE
        val wantsBlackA = a.criteria.side == GameSideSelection.BLACK
        val wantsBlackB = b.criteria.side == GameSideSelection.BLACK

        return when {
            wantsWhiteA && !wantsWhiteB -> a to b

            wantsWhiteB && !wantsWhiteA -> b to a

            wantsBlackA && !wantsBlackB -> b to a

            wantsBlackB && !wantsBlackA -> a to b

            // Seek ids are random UUIDs, so comparing them is a fair coin that
            // needs no RNG and gives every node the same answer.
            a.id < b.id -> a to b

            else -> b to a
        }
    }

    /**
     * Whether a waiting seek may be offered to [seeker].
     *
     * Runs inside the queue lock, which is what makes "not myself" and "not
     * someone I just declined" race-proof rather than advisory.
     */
    private fun isEligible(
        open: MatchmakingOpenSeek,
        seeker: MatchmakingSeek,
    ): Boolean {
        val waiting = store.seek(open.seekId)

        // A seek id in the queue with no seek behind it is a leftover from an
        // expired key; skipping it here is also how it gets cleaned up.
        if (waiting == null) {
            queue.withdraw(seeker.criteria.pool, open.seekId)

            return false
        }

        if (waiting.userId == seeker.userId) return false
        if (store.pairingOfUser(waiting.userId) != null) return false

        // Both cooldowns — a decline standing, or the pair having just played.
        // Checked here, inside the pool lock, so the answer cannot go stale
        // between the decision and the seating.
        //
        // Only the second is an anti-cheat measure. A decline means "not this
        // opponent right now" and is a plain courtesy that keeps applying; the
        // repeat cooldown goes quiet with the master switch, including for keys
        // still standing from before it was flipped.
        if (store.onCooldown(waiting.userId, seeker.userId)) return false

        return !(antiCheat.enabled && store.onRepeatCooldown(waiting.userId, seeker.userId))
    }

    private fun publish(pairing: MatchmakingPairing) {
        listOf(pairing.white.userId, pairing.black.userId).forEach { userId ->
            push(userId, stateOf(userId, pairing))
        }
    }

    private fun publishMatched(
        pairing: MatchmakingPairing,
        gameId: String,
    ) {
        listOf(pairing.white.userId, pairing.black.userId).forEach { userId ->
            push(userId, matchedState(gameId))
        }
    }

    private fun publishSearching(pairing: MatchmakingPairing) {
        listOf(pairing.white, pairing.black).forEach { seek ->
            push(seek.userId, searchingState(seek))
        }
    }

    private fun push(
        userId: Long,
        state: MatchmakingStateDto,
    ) {
        eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), DESTINATION, state))
    }

    /** The offer or the search [userId] already has: what a resent search gets back. */
    private fun runningState(userId: Long): MatchmakingStateDto? =
        store.pairingOfUser(userId)?.let { stateOf(userId, it) }
            ?: store.seekOfUser(userId)?.let { searchingState(it) }

    private fun stateOf(
        userId: Long,
        pairing: MatchmakingPairing,
    ): MatchmakingStateDto {
        val mine = pairing.seekOf(userId)
        val theirs = pairing.opponentOf(userId)
        val accepted = pairing.acceptedBy(userId)

        return MatchmakingStateDto(
            phase = if (accepted) MatchmakingPhase.AWAITING_OPPONENT else MatchmakingPhase.PROPOSED,
            criteria = mine.criteria.toDto(),
            pairing =
                MatchmakingPairingDto(
                    id = pairing.id,
                    opponent = userMapper.mapToDto(loadUser(theirs.userId)),
                    opponentRating = theirs.rating,
                    yourRating = mine.rating,
                    bet = mine.criteria.bet,
                    payout = payoutOf(mine.criteria.bet),
                    expiresAt = pairing.expiresAtEpochMs,
                    youAccepted = accepted,
                    opponentAccepted = pairing.acceptedBy(theirs.userId),
                    windowSeconds = properties.proposalTimeout.seconds,
                ),
        )
    }

    private fun searchingState(seek: MatchmakingSeek) =
        MatchmakingStateDto(
            phase = MatchmakingPhase.SEARCHING,
            criteria = seek.criteria.toDto(),
            pool = poolStats(seek.criteria),
        )

    private fun matchedState(gameId: String) = MatchmakingStateDto(phase = MatchmakingPhase.MATCHED, gameId = gameId)

    private fun idleState() = MatchmakingStateDto(phase = MatchmakingPhase.IDLE)

    /**
     * What the winner takes: the pot less the house cut, matching what
     * [MoneyService.settle] actually pays. Quoting the undiscounted double would
     * be a number the player never receives.
     */
    private fun payoutOf(bet: BigDecimal): BigDecimal {
        val pot = bet.multiply(BigDecimal(2))
        val rake = bet.multiply(moneyProperties.settlementRake)

        return pot.subtract(rake).setScale(2, RoundingMode.DOWN)
    }

    private fun ratingOf(
        userId: Long,
        criteria: MatchmakingCriteria,
    ): Int {
        val speed = SpeedClassifier.classify(criteria.timeLimit, criteria.time, criteria.timeIncrement)

        return userRatingRepository
            .findByUserIdAndVariantAndSpeed(userId, criteria.variant, speed)
            ?.rating
            ?.roundToInt()
            ?: DEFAULT_RATING
    }

    private fun requireMembership(
        pairingId: String,
        userId: Long,
    ): MatchmakingPairing {
        val pairing =
            store.pairing(pairingId)
                ?: throw ApiException(HttpStatus.GONE, "The match offer expired")

        if (!pairing.includes(userId)) {
            throw ApiException(HttpStatus.FORBIDDEN, "Not your match offer")
        }

        return pairing
    }

    private fun loadUser(userId: Long): User =
        userRepository.findById(userId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User $userId not found")
        }

    /**
     * A locked account may not enter matchmaking, for the same reason it may not
     * create or accept a lobby game. Cancelling is deliberately not guarded — an
     * exit must never be blocked.
     */
    private fun requireUnlocked(user: User) {
        val userId = user.id ?: return

        if (accountLockProvider.lockFor(userId) != null) {
            throw ApiException(HttpStatus.LOCKED, "Your account is locked")
        }
    }

    /**
     * Serialises everything that mutates one pairing. Accept and decline both
     * read-modify-write it from whichever node the player happens to be on.
     */
    private fun <T> withPairing(
        pairingId: String,
        block: () -> T,
    ): T {
        val lock = redissonClient.getLock("$PAIRING_LOCK_PREFIX$pairingId")

        if (!lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS)) {
            throw ApiException(HttpStatus.CONFLICT, "Try again")
        }

        return try {
            block()
        } finally {
            if (lock.isHeldByCurrentThread) lock.unlock()
        }
    }

    private fun MatchmakingSearchDto.toCriteria() =
        MatchmakingCriteria(
            variant = variant,
            timeLimit = timeLimit,
            time = time,
            timeIncrement = timeIncrement,
            bet = bet,
            recordable = recordable,
            side = side,
            screenCapable = screenCapable,
        )

    private fun MatchmakingCriteria.toDto() =
        MatchmakingSearchDto(
            bet = bet,
            time = time,
            timeIncrement = timeIncrement,
            timeLimit = timeLimit,
            variant = variant,
            recordable = recordable,
            side = side,
            screenCapable = screenCapable,
        )

    companion object {
        /**
         * Appended to `/topic/user/{id}` by the after-commit dispatcher, matching
         * how notifications and running games are pushed. The security config's
         * per-user destination rule already restricts the topic to its owner.
         */
        const val DESTINATION = "/matchmaking"

        private const val DEFAULT_RATING = 1500

        private const val PAIRING_LOCK_PREFIX = "mm:pairing:lock:"
        private const val LOCK_WAIT_SECONDS = 3L
        private const val LOCK_LEASE_SECONDS = 5L

        /**
         * Kept a little past the deadline so the sweeper still finds the pairing
         * it has to refund rather than racing the key's own expiry.
         */
        private val PAIRING_TTL_SLACK: Duration = Duration.ofSeconds(30)
    }
}
