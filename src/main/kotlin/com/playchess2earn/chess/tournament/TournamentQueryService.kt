package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.tournament.dto.TournamentBoardDto
import com.playchess2earn.chess.tournament.dto.TournamentDayBucketDto
import com.playchess2earn.chess.tournament.dto.TournamentDayDto
import com.playchess2earn.chess.tournament.dto.TournamentDetailDto
import com.playchess2earn.chess.tournament.dto.TournamentEligibilityDto
import com.playchess2earn.chess.tournament.dto.TournamentLeaderRowDto
import com.playchess2earn.chess.tournament.dto.TournamentRecordDto
import com.playchess2earn.chess.tournament.dto.TournamentSpeedRecordDto
import com.playchess2earn.chess.tournament.dto.TournamentPageDto
import com.playchess2earn.chess.tournament.dto.TournamentReachDto
import com.playchess2earn.chess.tournament.dto.TournamentStandingsPageDto
import com.playchess2earn.chess.tournament.dto.TournamentStandingsStompDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.springframework.data.domain.PageRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import kotlin.math.roundToInt
import java.time.format.DateTimeFormatter

/**
 * Where a player sits relative to the last paying place.
 *
 * Exactly one of the two is set: [pointsToZone] while outside the prize zone,
 * [cushion] while inside it.
 */
/** A player's rating in one speed today, and its movement over the window. */
private data class LiveRating(
    val rating: Int,
    val delta: Int?,
)

private data class PrizeStanding(
    val pointsToZone: Int?,
    val cushion: Int?,
)

/** The lobby's filter bar, as one value. */
data class TournamentScheduleFilter(
    val from: Instant,
    val to: Instant,
    val variant: GameVariant? = null,
    val speed: Speed? = null,
    val source: TournamentSource? = null,
    val prizeModel: TournamentPrizeModel? = null,
    val minDurationMins: Int? = null,
    val maxDurationMins: Int? = null,
    val query: String? = null,
    val joinedOnly: Boolean = false,
)

/**
 * Every read of a tournament.
 *
 * `@Transactional(readOnly = true)` on the class rather than per method: the
 * entities here are lazily associated (organizer, player → user), and a read
 * that escapes its session throws `LazyInitializationException` at mapping time
 * — the exact failure that took down the puzzle hub before `PuzzleQueryService`
 * gained the same annotation.
 */
@Service
@Transactional(readOnly = true)
class TournamentQueryService(
    private val tournamentRepository: TournamentRepository,
    private val tournamentPlayerRepository: TournamentPlayerRepository,
    private val tournamentReminderRepository: TournamentReminderRepository,
    private val tournamentPairingRepository: TournamentPairingRepository,
    private val tournamentEntrantResolver: TournamentEntrantResolver,
    private val userRepository: UserRepository,
    private val mapper: TournamentMapper,
    private val broadcaster: TournamentBroadcaster,
    private val gameRepository: GameRepository,
    private val followRepository: FollowRepository,
    private val viewerCountService: GameViewerCountService,
    private val visitService: TournamentVisitService,
    private val userRatingRepository: UserRatingRepository,
    private val ratingHistoryRepository: RatingHistoryRepository,
    private val sponsorBlurbPort: SponsorBlurbPort,
) {
    /**
     * Pushes the live scoreboard to everyone watching the tournament, when a
     * result lands. A late joiner gets [snapshotOf] for itself on subscribing.
     *
     * The payload is public data only — the topic is watchable by a guest, so
     * no prize, entry fee or pairing rides it.
     */
    fun publishSnapshot(tournamentId: String) {
        snapshotOf(tournamentId)?.let(broadcaster::publishStandings)
    }

    /** The scoreboard as it stands, null for a tournament that is gone. */
    fun snapshotOf(tournamentId: String): TournamentStandingsStompDto? {
        val tournament = tournamentRepository.findById(tournamentId).orElse(null) ?: return null
        val playerCount = tournamentPlayerRepository.countByTournamentId(tournamentId)

        val rows =
            tournamentPlayerRepository
                .findRanked(tournamentId, PageRequest.of(0, SNAPSHOT_ROWS))
                .content
                .mapIndexed { index, player ->
                    TournamentStandingsStompDto.Row(
                        rank = index + 1,
                        userId = player.user.id ?: 0L,
                        nickname = player.user.nickname,
                        avatarUrl = player.user.avatarUrl,
                        rating = player.seedRating,
                        points = player.points,
                        gamesPlayed = player.gamesPlayed,
                        onFire = player.onFire,
                        lastScores = scoreSequence(tournamentId, player),
                    )
                }

        return TournamentStandingsStompDto(
            id = tournament.id,
            status = tournament.status,
            serverNow = Instant.now().toEpochMilli(),
            startsAt = tournament.startsAt.toEpochMilli(),
            endsAt = tournament.endsAt.toEpochMilli(),
            playerCount = playerCount,
            boardsLive = tournamentPairingRepository.countByTournamentIdAndFinishedAtIsNull(tournamentId),
            chatOnline = viewerCountService.count(GameViewerCountService.tournamentRoom(tournamentId)),
            // Monotonic without a counter of its own: the clock only moves
            // forward, so a client can drop a frame that arrives late.
            version = Instant.now().toEpochMilli(),
            standings = rows,
        )
    }

    /**
     * One page of the lobby schedule.
     *
     * Serves Day, Week and Month alike — the caller sends absolute epoch bounds,
     * because only the client knows its timezone and the server must never guess
     * one for it.
     */
    fun getSchedule(
        filter: TournamentScheduleFilter,
        viewerId: Long?,
        page: Int,
        size: Int,
    ): TournamentPageDto {
        val now = Instant.now()
        val results =
            tournamentRepository.findSchedule(
                from = filter.from,
                to = filter.to,
                variant = filter.variant,
                speed = filter.speed,
                source = filter.source,
                prizeModel = filter.prizeModel,
                minDuration = filter.minDurationMins,
                maxDuration = filter.maxDurationMins,
                query = filter.query?.trim()?.takeIf { it.isNotEmpty() },
                joinedOnly = filter.joinedOnly,
                viewerId = viewerId,
                pageable = PageRequest.of(page, size),
            )

        val ids = results.content.map { it.id }
        val counts = countsFor(ids)
        val joined = joinedIdsFor(ids, viewerId)
        val reminded = remindedIdsFor(ids, viewerId)

        return TournamentPageDto(
            items =
                results.content.map {
                    mapper.toCardDto(
                        it,
                        counts[it.id] ?: 0L,
                        joined.contains(it.id),
                        reminded.contains(it.id),
                        now,
                    )
                },
            total = results.totalElements,
            page = page,
            size = size,
        )
    }

    /**
     * Per-day counts for the month calendar and the week timeline's column heads.
     *
     * One aggregate serves both surfaces — a second endpoint returning the same
     * numbers grouped differently would only be two things to keep in step.
     */
    fun getCalendar(
        from: Instant,
        to: Instant,
        viewerId: Long?,
    ): List<TournamentDayDto> {
        val buckets = tournamentRepository.findCalendarBuckets(from, to)
        val joinedDays =
            viewerId
                ?.let { tournamentRepository.findJoinedCalendarDays(it, from, to) }
                ?.map { DAY_FORMAT.format(it) }
                ?.toSet()
                ?: emptySet()

        return buckets
            .groupBy { DAY_FORMAT.format(it.getDay()) }
            .map { (date, rows) ->
                TournamentDayDto(
                    date = date,
                    total = rows.sumOf { it.getTotal() },
                    bySpeed =
                        rows
                            .map {
                                TournamentDayBucketDto(
                                    speed = Speed.valueOf(it.getSpeed()),
                                    timeBaseMs = it.getTimeBaseMs(),
                                    timeIncrementMs = it.getTimeIncrementMs(),
                                    count = it.getTotal(),
                                )
                            }.sortedByDescending { it.count },
                    joined = joinedDays.contains(date),
                    sponsored = rows.any { it.getSponsored() },
                )
            }.sortedBy { it.date }
    }

    fun getTournament(
        tournamentId: String,
        viewer: User?,
    ): TournamentDetailDto {
        val tournament = require(tournamentId)
        val now = Instant.now()
        val playerCount = tournamentPlayerRepository.countByTournamentId(tournamentId)
        val me = viewer?.id?.let { tournamentPlayerRepository.findByTournamentIdAndUserId(tournamentId, it) }
        val standing = me?.let { prizeStanding(tournament, it, playerCount) }

        return mapper.toDetailDto(
            tournament = tournament,
            playerCount = playerCount,
            boardsLive = tournamentPairingRepository.countByTournamentIdAndFinishedAtIsNull(tournamentId),
            // A registered brand's words, as they are today; a credit-only
            // sponsor has no brand to ask.
            sponsorAbout = tournament.sponsorId?.let(sponsorBlurbPort::aboutOf),
            me = me,
            myRank = me?.let { rankOf(tournamentId, it) },
            pointsToPrizeZone = standing?.pointsToZone,
            chatOnline = viewerCountService.count(GameViewerCountService.tournamentRoom(tournamentId)),
            prizeChance =
                me?.let {
                    TournamentPrizeChance.estimate(
                        now = now,
                        startedAt = tournament.startedAt,
                        endsAt = tournament.endsAt,
                        gamesPlayed = it.gamesPlayed,
                        timeBaseMs = tournament.timeBaseMs,
                        timeIncrementMs = tournament.timeIncrementMs,
                        pointsToPrizeZone = standing?.pointsToZone,
                        cushion = standing?.cushion,
                    )
                },
            // The same model asked a second question: what a win would be
            // worth. Winning moves the gap and the cushion by the base award,
            // so the answer is the estimate with those two numbers shifted —
            // no new arithmetic, and nothing the player has to be told twice.
            prizeChanceIfWin =
                me?.let {
                    TournamentPrizeChance.estimate(
                        now = now,
                        startedAt = tournament.startedAt,
                        endsAt = tournament.endsAt,
                        gamesPlayed = it.gamesPlayed + 1,
                        timeBaseMs = tournament.timeBaseMs,
                        timeIncrementMs = tournament.timeIncrementMs,
                        pointsToPrizeZone =
                            standing?.pointsToZone?.minus(TournamentScoring.WIN_POINTS),
                        cushion = standing?.cushion?.plus(TournamentScoring.WIN_POINTS),
                    )
                },
            winnersByPlace = winnersByPlace(tournamentId, tournament),
            viewerIsOrganizer = viewer?.id != null && viewer.id == tournament.organizer.id,
            now = now,
        )
    }

    /**
     * The boards in play, lowest board number first.
     *
     * Board 1 is the top of the standings by construction — the allocator hands
     * out the lowest free number — so the order is already the interesting one.
     * The position comes from `game`, the standing from here; a spectator wants
     * both in one place.
     */
    fun getBoards(tournamentId: String): List<TournamentBoardDto> {
        val pairings = tournamentPairingRepository.findAllByTournamentIdAndFinishedAtIsNull(tournamentId)

        if (pairings.isEmpty()) return emptyList()

        val userIds = pairings.flatMap { listOf(it.whiteUserId, it.blackUserId) }.toSet()

        val players =
            tournamentPlayerRepository
                .findAllByTournamentId(tournamentId)
                .filter { it.user.id in userIds }
                .associateBy { it.user.id }

        val ranks = playerRanks(tournamentId)
        // One Redis round trip for the whole grid rather than one per board.
        val rooms = pairings.associate { it.gameId to GameViewerCountService.gameRoom(it.gameId) }
        val byRoom = viewerCountService.counts(rooms.values.toList())
        val watchers = rooms.mapValues { byRoom[it.value] ?: 0 }

        return pairings
            .sortedBy { it.boardNumber }
            .mapNotNull { pairing ->
                val white = players[pairing.whiteUserId] ?: return@mapNotNull null
                val black = players[pairing.blackUserId] ?: return@mapNotNull null
                val game = gameRepository.findById(pairing.gameId).orElse(null)
                val lastMove = game?.lastMove

                TournamentBoardDto(
                    gameId = pairing.gameId,
                    boardNumber = pairing.boardNumber,
                    white = toBoardPlayer(white, ranks),
                    black = toBoardPlayer(black, ranks),
                    fen = game?.fen,
                    startedAt = pairing.startedAt.toEpochMilli(),
                    isFinished = pairing.finishedAt != null,
                    whiteTimeMs = game?.whitePlayerTime ?: 0,
                    blackTimeMs = game?.blackPlayerTime ?: 0,
                    // Only once a clock is genuinely running: an unlimited game
                    // has no clock to tick, and before the second move neither
                    // side has spent anything, so there is nothing to count down
                    // from.
                    turn =
                        game
                            ?.takeIf { it.timeLimit == GameTimeLimit.LIMITED && it.moves.size > 1 }
                            ?.currentSide,
                    lastMoveAt = lastMove?.time,
                    watchers = watchers[pairing.gameId] ?: 0,
                )
            }
    }

    private fun toBoardPlayer(
        player: TournamentPlayer,
        ranks: Map<Long, Int>,
    ) = TournamentBoardDto.Player(
        userId = player.user.id ?: 0L,
        nickname = player.user.nickname,
        avatarUrl = player.user.avatarUrl,
        rating = player.seedRating,
        rank = ranks[player.user.id],
        points = player.points,
        title = player.user.title,
        reputation = player.user.reputation,
    )

    /** One ordered pass over the field, rather than a rank query per board. */
    private fun playerRanks(tournamentId: String): Map<Long, Int> =
        tournamentPlayerRepository
            .findRanked(tournamentId, PageRequest.of(0, SNAPSHOT_ROWS))
            .content
            .asSequence()
            .mapIndexedNotNull { index, player -> player.user.id?.let { it to index + 1 } }
            .toMap()

    /**
     * Who has earned the most across the schedule, optionally within one speed.
     *
     * Ranked on points rather than prize money: a free arena counts the same as
     * a paid one, because this is a board about playing.
     */
    fun getLeaderboard(
        speed: Speed?,
        limit: Int,
    ): List<TournamentLeaderRowDto> {
        val rows = tournamentPlayerRepository.findLeaderboard(speed, PageRequest.of(0, limit))
        val live = if (speed == null) emptyMap() else liveRatings(rows.mapNotNull { it.getUserId() }, speed)

        return rows.mapIndexed { index, row ->
            val current = live[row.getUserId()]

            TournamentLeaderRowDto(
                rank = index + 1,
                userId = row.getUserId(),
                nickname = row.getNickname(),
                avatarUrl = row.getAvatarUrl(),
                title = row.getTitle(),
                // With a speed chosen the row is about that speed, so it shows
                // the player's rating in it today. Without one the board spans
                // every category, and the only figure that means anything
                // across all of them is the best rating they have entered with.
                rating = current?.rating ?: row.getRating(),
                ratingDelta = current?.delta,
                tournaments = row.getTournaments(),
                points = row.getPoints(),
                wins = row.getWins(),
                earned = row.getPrize() ?: BigDecimal.ZERO,
            )
        }
    }

    /**
     * Today's rating in one speed for a whole leaderboard page, and how far it
     * has moved over [RATING_WINDOW_DAYS].
     *
     * Two batched queries, not one per row. Classic is the variant every
     * leaderboard speed is understood in — the per-speed tabs select a speed,
     * not a variant, and mixing variants into one figure would make the delta
     * mean nothing.
     */
    private fun liveRatings(
        userIds: List<Long>,
        speed: Speed,
    ): Map<Long, LiveRating> {
        if (userIds.isEmpty()) return emptyMap()

        val since = Date.from(Instant.now().minus(Duration.ofDays(RATING_WINDOW_DAYS)))

        val baselines =
            ratingHistoryRepository
                .findBaselines(userIds, GameVariant.CLASSIC, speed, since)
                .associate { it.getUserId() to it.getRating() }

        return userRatingRepository
            .findAllByUserIdInAndVariantAndSpeed(userIds, GameVariant.CLASSIC, speed)
            .associate { row ->
                val userId = row.user.id!!
                // No baseline means no rated game in the window — nothing has
                // moved, so there is no delta to draw rather than a zero.
                val delta = baselines[userId]?.let { (row.rating - it).roundToInt() }

                userId to LiveRating(row.rating.roundToInt(), delta?.takeIf { it != 0 })
            }
    }

    /** One player's own record, per speed and in total. */
    fun getRecord(viewer: User): TournamentRecordDto {
        val userId = viewer.id!!
        // Keyed by the enum's own name: the native median query cannot project a
        // Kotlin enum, so it comes back as the stored string.
        val medians = tournamentPlayerRepository.findMyMedians(userId).associateBy { it.getSpeed() }
        val overall = tournamentPlayerRepository.findMyOverallMedians(userId)

        val bySpeed =
            tournamentPlayerRepository
                .findMyRecord(userId)
                .map {
                    val median = medians[it.getSpeed().name]

                    TournamentSpeedRecordDto(
                        speed = it.getSpeed(),
                        tournaments = it.getTournaments(),
                        points = it.getPoints(),
                        wins = it.getWins(),
                        earned = it.getPrize() ?: BigDecimal.ZERO,
                        pointsAvg = median?.getPointsMedian(),
                        rankAvgPct = median?.getRankPctMedian(),
                    )
                }.sortedByDescending { it.tournaments }

        return TournamentRecordDto(
            nickname = viewer.nickname,
            tournaments = bySpeed.sumOf { it.tournaments },
            points = bySpeed.sumOf { it.points },
            wins = bySpeed.sumOf { it.wins },
            earned = bySpeed.fold(BigDecimal.ZERO) { sum, it -> sum.add(it.earned) },
            pointsAvg = overall?.getPointsMedian(),
            rankAvgPct = overall?.getRankPctMedian(),
            bySpeed = bySpeed,
        )
    }

    /**
     * A brand's public events, for its sponsor page.
     *
     * Called directly by `sponsor` rather than through a port: this is the fat
     * direction, and a port for it would mean re-declaring most of
     * `TournamentCardDto` over there. The thin direction — one question about a
     * brand, asked while creating a tournament — is the one with a port.
     *
     * Public events only: this feeds the page the world reads. The campaign
     * screen wants the brand's private ones too and goes through [rowsByIds].
     */
    fun sponsorRows(
        sponsorId: Long,
        limit: Int = SPONSOR_ROW_LIMIT,
    ): List<SponsorTournamentRow> {
        val tournaments =
            tournamentRepository.findAllBySponsorIdAndVisibilityOrderByStartsAtDesc(
                sponsorId,
                TournamentVisibility.PUBLIC,
                PageRequest.of(0, limit.coerceIn(1, SPONSOR_ROW_LIMIT)),
            )

        return toRows(tournaments)
    }

    /**
     * The same rows, for a known set of events rather than for a brand.
     *
     * **Deliberately unfiltered by visibility**, unlike [sponsorRows]. That one
     * feeds a page the world reads, so it may only answer with public events.
     * This one answers for a campaign's own event list, and the id set *is* the
     * authorization: those ids come out of `sponsor_campaign_events`, whose rows
     * belong to one campaign of one brand, and `SponsorGuard` has already
     * checked the caller against that brand before this is reached. Filtering
     * here would hide a private event from the brand that paid for it — which
     * is exactly the bug in reusing [sponsorRows] for this.
     *
     * Bounded like its sibling: a campaign cannot realistically hold more
     * events than the cap, and an unbounded `IN` is not a thing to hand a
     * database on a read path.
     */
    fun rowsByIds(ids: Collection<String>): List<SponsorTournamentRow> {
        if (ids.isEmpty()) return emptyList()

        val found = tournamentRepository.findAllById(ids.take(SPONSOR_ROW_LIMIT))

        return toRows(found.sortedByDescending { it.startsAt })
    }

    /**
     * A brand's events that have not started yet, the soonest first: what its
     * campaign builder offers to add to a campaign (EG-605).
     *
     * Exposed for `sponsor` as the same root-package direct call as
     * [rowsByIds], and unfiltered by visibility for the same reason: these are
     * the brand's own events, read for the brand. `sponsor` takes out the ones
     * a campaign already holds; this module does not know campaigns.
     *
     * Bounded like its siblings, at the soonest [SPONSOR_ROW_LIMIT].
     */
    fun scheduledRowsForSponsor(sponsorId: Long): List<SponsorTournamentRow> =
        toRows(
            tournamentRepository.findAllBySponsorIdAndStatusOrderByStartsAtAscIdAsc(
                sponsorId,
                TournamentStatus.SCHEDULED,
                PageRequest.of(0, SPONSOR_ROW_LIMIT),
            ),
        )

    /**
     * Whether any of [ids] is a youth event (EG-602).
     *
     * Exposed for `sponsor`, whose gate 2 keeps money missions off a campaign
     * that holds one. It is the same root-package direct call as [rowsByIds],
     * and unfiltered by visibility for the same reason: the ids come from a
     * campaign's own rows.
     *
     * Unlike [rowsByIds], it is not capped. A youth event past the cap would
     * let a money mission onto it, so every id is asked about, a bounded list
     * at a time, with one `exists` per list and no rows loaded. No ids means
     * no query.
     */
    fun anyYouth(ids: Collection<String>): Boolean =
        ids.distinct().chunked(SPONSOR_ROW_LIMIT).any { tournamentRepository.existsByIdInAndYouthTrue(it) }

    /**
     * Three queries, not N+1: the events are already in hand, and this adds
     * their entrant counts and their winners.
     *
     * The pool is computed with [TournamentPrizes.poolFor] rather than read from
     * `pot`, which is only written at settlement and would report zero for
     * everything that has not finished yet.
     */
    private fun toRows(tournaments: List<Tournament>): List<SponsorTournamentRow> {
        if (tournaments.isEmpty()) return emptyList()

        val ids = tournaments.map { it.id }
        val entrants = tournamentPlayerRepository.countsByTournamentIds(ids).associate { it.getTournamentId() to it.getTotal() }
        val winners = tournamentRepository.findWinners(ids).associateBy { it.getTournamentId() }

        return tournaments.map { tournament ->
            val count = entrants[tournament.id] ?: 0L

            SponsorTournamentRow(
                id = tournament.id,
                name = tournament.name,
                slug = tournament.slug,
                speed = tournament.speed,
                timeBaseMs = tournament.timeBaseMs,
                timeIncrementMs = tournament.timeIncrementMs,
                startsAt = tournament.startsAt,
                endsAt = tournament.endsAt,
                status = tournament.status,
                youth = tournament.youth,
                eventClass = tournament.eventClass,
                entrants = count,
                pool = TournamentPrizes.poolFor(tournament, count),
                sponsorBoost = tournament.sponsorAmount,
                // Only a finished event has one, and only if somebody placed.
                winnerNickname = winners[tournament.id]?.getNickname(),
                winnerAvatarUrl = winners[tournament.id]?.getAvatarUrl(),
            )
        }
    }

    /**
     * The games of [tournamentId] that are still being played.
     *
     * Exposed for `sponsor`, whose watch missions need to know which boards
     * count as this event's — the same root-package direct call `sponsorRows`
     * uses, rather than a port for one list of ids.
     */
    fun liveGameIds(tournamentId: String): List<String> = tournamentPairingRepository
        .findAllByTournamentIdAndFinishedAtIsNull(tournamentId)
        .map { it.gameId }

    /**
     * Whether this person is in that event's field.
     *
     * Exposed for `sponsor`, whose missions may be limited to entrants — the
     * same root-package direct call `sponsorRows` uses, rather than a port for
     * one boolean.
     */
    fun hasEntered(tournamentId: String, userId: Long): Boolean =
        tournamentPlayerRepository.existsByTournamentIdAndUserId(tournamentId, userId)

    /**
     * Where [userId] finished in [tournamentId], when that place paid
     * (EG-604): a place and a prize above zero on an event that has settled.
     * Null for anything else — an event not settled yet, a place with no
     * prize, a player who did not enter, an event that does not exist.
     *
     * Exposed for `sponsor`, which asks a prize winner of a brand's event
     * before the brand may name them — the same root-package direct call
     * [hasEntered] is. Settled, because settlement is what writes `place` and
     * `prize`; before it they are not final.
     */
    fun prizePlaceOf(tournamentId: String, userId: Long): TournamentPlayerPrize? {
        val player = tournamentPlayerRepository.findByTournamentIdAndUserId(tournamentId, userId) ?: return null
        val place = player.place ?: return null

        if (player.prize.signum() <= 0 || player.tournament.settledAt == null) return null

        return TournamentPlayerPrize(place = place, prize = player.prize)
    }

    /**
     * [sponsorId]'s events that a balance actually funded, for the brand's
     * money statement (EG-610): every one of them when [ids] is null, else
     * those of [ids] that are this brand's. An empty [ids] — a campaign with
     * no events yet — is none of them, never all.
     *
     * Exposed for `sponsor` as the same root-package direct call [rowsByIds]
     * is, and unfiltered by visibility for the same reason: the brand's guard
     * has already run, and a private event is still the brand's money.
     *
     * See [SponsorLedgerLeg] for why `mixed` is worth a query of its own.
     */
    fun sponsorLedgerLegs(
        sponsorId: Long,
        ids: Collection<String>?,
    ): List<SponsorLedgerLeg> {
        val rows =
            when {
                ids == null -> tournamentRepository.findSponsorLedgerLegs(sponsorId)
                ids.isEmpty() -> return emptyList()
                else -> tournamentRepository.findSponsorLedgerLegsIn(sponsorId, ids.distinct())
            }

        return rows.map {
            SponsorLedgerLeg(
                tournamentId = it.getTournamentId(),
                name = it.getName(),
                funderUserId = it.getFunderUserId(),
                mixed = it.getMixed(),
            )
        }
    }

    /** What [sponsorId] still has held against events that have not settled. */
    fun sponsorOutstandingBoost(sponsorId: Long): java.math.BigDecimal =
        tournamentRepository.sumOutstandingSponsorBoost(sponsorId)

    /**
     * Every entry into [sponsorId]'s events.
     *
     * Distinct from [sponsorPlayersReached]: somebody who played three of the
     * brand's tournaments is one person reached and three joins, and a brand
     * reconciling a campaign wants both numbers rather than one of them
     * silently standing in for the other.
     */
    fun sponsorEntries(sponsorId: Long): Long =
        tournamentRepository.countEntriesBySponsor(sponsorId)

    /** Distinct people who have played in [sponsorId]'s events. Exact. */
    fun sponsorPlayersReached(sponsorId: Long): Long =
        tournamentRepository.countPlayersReachedBySponsor(sponsorId)

    fun resolveSlug(slug: String): Tournament =
        tournamentRepository.findBySlug(slug)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No tournament with code $slug")

    /**
     * One page of the standings.
     *
     * The prize column is derived from the ladder rather than from the player
     * row, so a running tournament shows what each place is currently on course
     * for; [TournamentPlayer.prize] only becomes authoritative at settlement.
     */
    fun getStandings(
        tournamentId: String,
        viewerId: Long?,
        query: String?,
        page: Int,
        size: Int,
    ): TournamentStandingsPageDto {
        val tournament = require(tournamentId)
        val playerCount = tournamentPlayerRepository.countByTournamentId(tournamentId)
        val pool = TournamentPrizes.poolFor(tournament, playerCount)
        val places = TournamentPrizes.placesFor(tournament, pool, playerCount)
        val pageable = PageRequest.of(page, size)
        val trimmed = query?.trim()?.takeIf { it.isNotEmpty() }

        val results =
            if (trimmed == null) {
                tournamentPlayerRepository.findRanked(tournamentId, pageable)
            } else {
                tournamentPlayerRepository.searchRanked(tournamentId, trimmed, pageable)
            }

        // One query for the whole page's follow edges, not one per row.
        val pageUserIds = results.content.mapNotNull { it.user.id }
        val followed =
            if (viewerId == null || pageUserIds.isEmpty()) {
                emptySet()
            } else {
                followRepository.findFollowedIds(viewerId, pageUserIds).toSet()
            }

        // A filtered page is a search result, not a ladder position — ranks there
        // come from the player's real standing, not from where they landed in the
        // filtered list.
        val items =
            results.content.mapIndexed { index, player ->
                val rank = if (trimmed == null) page * size + index + 1 else rankOf(tournamentId, player)

                mapper.toStandingDto(
                    player = player,
                    rank = rank,
                    lastScores = scoreSequence(tournamentId, player),
                    prize = places.getOrNull(rank - 1)?.amount ?: BigDecimal.ZERO,
                    viewerId = viewerId,
                    isFollowing = player.user.id in followed,
                )
            }

        return TournamentStandingsPageDto(
            items = items,
            total = results.totalElements,
            page = page,
            size = size,
            paidPlaces = places.size,
            serverNow = Instant.now().toEpochMilli(),
        )
    }

    /**
     * What a sponsor's placement here is reaching.
     *
     * Every figure is one the arena already knows; none of them is new
     * instrumentation except the page count. Money in play is computed from the
     * live field rather than read off `Tournament.pot`, which stays zero until
     * settlement — i.e. for the whole of the event a sponsor is watching.
     */
    fun getReach(tournamentId: String): TournamentReachDto {
        val tournament = require(tournamentId)
        val playerCount = tournamentPlayerRepository.countByTournamentId(tournamentId)
        val open = tournamentPairingRepository.findAllByTournamentIdAndFinishedAtIsNull(tournamentId)

        val viewersNow =
            if (open.isEmpty()) {
                0
            } else {
                viewerCountService.counts(open.map { GameViewerCountService.gameRoom(it.gameId) }).values.sum()
            }

        return TournamentReachDto(
            pageViewsToday = visitService.viewsToday(tournamentId),
            peakViewers = maxOf(tournament.peakViewers, viewersNow),
            viewersNow = viewersNow,
            chatOnline = viewerCountService.count(GameViewerCountService.tournamentRoom(tournamentId)),
            playerCount = playerCount,
            boardsLive = open.size.toLong(),
            moneyInPlay = TournamentPrizes.poolFor(tournament, playerCount),
        )
    }

    fun getEligibility(
        tournamentId: String,
        viewer: User,
    ): TournamentEligibilityDto {
        val tournament = require(tournamentId)
        val player = tournamentPlayerRepository.findByTournamentIdAndUserId(tournamentId, viewer.id!!)
        val entrant = tournamentEntrantResolver.resolve(tournament, viewer)

        return mapper.toEligibilityDto(
            TournamentEligibility.evaluate(
                tournament = tournament,
                entrant = entrant,
                joined = player != null && player.status != TournamentPlayerStatus.WITHDRAWN,
                playerCount = tournamentPlayerRepository.countByTournamentId(tournamentId),
                now = Instant.now(),
            ),
        )
    }

    private fun require(tournamentId: String): Tournament =
        tournamentRepository.findById(tournamentId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "No tournament with id $tournamentId")
        }

    /**
     * Where the viewer stands relative to the last paying place: the gap up to
     * it, or the cushion over the first player below it.
     *
     * The gap is read off the cut-off row rather than estimated: "one more
     * point" is the kind of guess that turns a lost prize into a support ticket.
     *
     * One query for both. The ladder down to the cut-off was already being
     * fetched and all but its last row thrown away; asking for one row more
     * gives the cushion for free, and the prize-chance estimate needs both
     * halves of the picture.
     */
    private fun prizeStanding(
        tournament: Tournament,
        me: TournamentPlayer,
        playerCount: Long,
    ): PrizeStanding {
        val places = TournamentPrizes.placesFor(tournament, TournamentPrizes.poolFor(tournament, playerCount), playerCount).size

        if (places == 0) return PrizeStanding(null, null)

        val page =
            tournamentPlayerRepository
                .findRanked(tournament.id, PageRequest.of(0, places + 1))
                .content

        val cutoff = page.getOrNull(places - 1) ?: return PrizeStanding(null, null)

        if (cutoff.id == me.id) {
            return PrizeStanding(null, cushionOver(me, page.getOrNull(places)))
        }

        val gap = cutoff.points - me.points

        return if (gap < 0) {
            PrizeStanding(null, cushionOver(me, page.getOrNull(places)))
        } else {
            PrizeStanding(gap + 1, null)
        }
    }

    /** Points in hand over the best player outside the zone, floored at zero. */
    private fun cushionOver(
        me: TournamentPlayer,
        firstOutside: TournamentPlayer?,
    ): Int = ((firstOutside?.let { me.points - it.points }) ?: me.points).coerceAtLeast(0)

    private fun rankOf(
        tournamentId: String,
        player: TournamentPlayer,
    ): Int =
        tournamentPlayerRepository
            .rankOf(
                tournamentId = tournamentId,
                points = player.points,
                performanceSum = player.performanceSum,
                seedRating = player.seedRating,
                playerId = player.id ?: 0L,
            ).toInt()

    /** The player's per-game points in play order — the standings' score chips. */
    private fun scoreSequence(
        tournamentId: String,
        player: TournamentPlayer,
    ): List<Int> {
        val userId = player.user.id ?: return emptyList()

        return tournamentPairingRepository
            .findAllForPlayer(tournamentId, userId)
            .filter { it.finishedAt != null }
            .map { if (it.whiteUserId == userId) it.whitePoints else it.blackPoints }
    }

    /** Who finished in each paying place, once settled. */
    private fun winnersByPlace(
        tournamentId: String,
        tournament: Tournament,
    ): Map<Int, TournamentWinner> {
        if (tournament.settledAt == null) return emptyMap()

        return tournamentPlayerRepository
            .findAllByTournamentId(tournamentId)
            .mapNotNull { player ->
                player.place?.let {
                    it to TournamentWinner(player.user.id ?: 0L, player.user.nickname)
                }
            }.toMap()
    }

    private fun countsFor(ids: List<String>): Map<String, Long> {
        if (ids.isEmpty()) return emptyMap()

        return tournamentPlayerRepository
            .countsByTournamentIds(ids)
            .associate { it.getTournamentId() to it.getTotal() }
    }

    private fun joinedIdsFor(
        ids: List<String>,
        viewerId: Long?,
    ): Set<String> {
        if (viewerId == null || ids.isEmpty()) return emptySet()

        return tournamentPlayerRepository.joinedTournamentIds(ids, viewerId).toSet()
    }

    /** One query for the whole page, like [joinedIdsFor] and for the same reason. */
    private fun remindedIdsFor(
        ids: List<String>,
        viewerId: Long?,
    ): Set<String> {
        if (viewerId == null || ids.isEmpty()) return emptySet()

        return tournamentReminderRepository.remindedTournamentIds(ids, viewerId).toSet()
    }

    /** Resolves a viewer id to the entity the eligibility resolver needs. */
    fun viewerOrNull(viewerId: Long?): User? = viewerId?.let { userRepository.findById(it).orElse(null) }

    private companion object {
        /** How far back the leaderboard's rating movement looks. */
        const val RATING_WINDOW_DAYS = 30L

        val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC)

        /** How much of the field one broadcast carries; the rest is paged over REST. */
        const val SNAPSHOT_ROWS = 50

        /**
         * How many events a brand page lists. Well above any real brand's run,
         * and it bounds a query that is public and uncached.
         */
        const val SPONSOR_ROW_LIMIT = 200
    }
}
