package com.playchess2earn.chess.player

import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.friend.FriendRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.player.dto.PlayerDto
import com.playchess2earn.chess.player.dto.PlayersResponseDto
import com.playchess2earn.chess.player.dto.PlayersStatsDto
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.PresenceProperties
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.isBot
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant


@Service
class PlayerService(
    private val userRepository: UserRepository,
    private val gameRepository: GameRepository,
    private val lobbyRepository: LobbyRepository,
    private val followRepository: FollowRepository,
    private val friendRepository: FriendRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val playerStatsRepository: PlayerStatsRepository,
    private val playerStatsReadRepository: PlayerStatsReadRepository,
    private val onlinePresenceService: OnlinePresenceService,
    private val presenceProperties: PresenceProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val inProgressStatuses = GameStatus.entries.filter { it.isInProgress }
    private val inProgressStatusNames = inProgressStatuses.map { it.name }

    /**
     * A page of the players leaderboard for [filter], ordered by [sorting].
     *
     * When the rating-type bar picks a category the page is re-sorted by that
     * category's rating — but only when the request is otherwise sorting by
     * rating, since the bar re-expresses the rating and has nothing to say about
     * winnings or activity. [viewerId] (the signed-in user, if any) drives the
     * per-row `following` flag and what presence they are allowed to see.
     */
    fun getPlayers(
        viewerId: Long?,
        pageable: Pageable,
        filter: PlayerFilter,
        sorting: PlayerSorting = PlayerSorting(),
    ): PlayersResponseDto {
        val categoryVariant = filter.categoryVariant
        val categorySpeed = filter.categorySpeed
        val hasCategory = categoryVariant != null || categorySpeed != null
        val orderByCategory = hasCategory && sorting.key == PlayerSortKey.RATING

        val presence = resolvePresence(viewerId)

        val spec = PlayerSpecifications
            .matching(filter, presence.visiblePlaying.keys, presence.visibleOnline, presence.visibleIdle)
            .let {
                when {
                    orderByCategory -> it.and(PlayerSpecifications.orderByCategoryRating(categoryVariant, categorySpeed))
                    sorting.key.isReadModel -> it.and(PlayerSpecifications.orderByStat(sorting.key, sorting.direction))
                    else -> it
                }
            }
        // Both spec-level orderings live in the query itself, so pass an unsorted
        // Pageable in those cases — otherwise Spring Data's own ORDER BY would
        // overwrite them. The `users` columns keep an id tiebreak so a row cannot
        // land on two pages or on neither.
        val effective = if (orderByCategory || sorting.key.isReadModel) {
            PageRequest.of(pageable.pageNumber, pageable.pageSize)
        } else {
            PageRequest.of(
                pageable.pageNumber,
                pageable.pageSize,
                Sort.by(sorting.direction, sorting.key.userProperty).and(Sort.by(Sort.Direction.ASC, "id")),
            )
        }

        val page = userRepository.findAll(spec, effective)
        val ids = page.content.mapNotNull { it.id }

        val stats = if (ids.isEmpty()) {
            emptyMap()
        } else {
            playerStatsReadRepository.findByUserIdIn(ids).associateBy { it.userId }
        }
        val followed = if (viewerId == null || ids.isEmpty()) {
            emptySet()
        } else {
            followRepository.findFollowedIds(viewerId, ids).toSet()
        }
        // Challenge-privacy per player (missing row → EVERYONE); friendIds is
        // resolved with the presence gating.
        val challengePolicies = if (ids.isEmpty()) {
            emptyMap()
        } else {
            userSettingsRepository.findByUserIdIn(ids).associate { it.userId to it.challengePolicy }
        }
        // When a category is selected, the displayed rating is the player's rating
        // in that category (absent → shown as unrated), not the headline rating.
        val categoryRatings = if (hasCategory && ids.isNotEmpty()) {
            playerStatsRepository.categoryRatingsFor(ids, categoryVariant?.name, categorySpeed?.name)
                .associate { it.userId to it.rating }
        } else {
            emptyMap()
        }

        val dtoPage = page.map { user ->
            val row = user.id?.let { stats[it] }

            PlayerDto(
                id = user.id!!,
                nickname = user.nickname,
                avatarUrl = user.avatarUrl,
                country = user.country,
                rating = if (hasCategory) user.id?.let { categoryRatings[it] } else user.rating,
                trend = row?.lastTrend ?: 0,
                title = playerTitleLabel(user.title, user.rating),
                backerBadgeLabel = user.backerBadgeLabel,
                backerBadgeIcon = user.backerBadgeIcon,
                isBot = user.isBot,
                joinedAt = user.createdAt?.time,
                games = row?.games ?: 0,
                wins = row?.wins ?: 0,
                draws = row?.draws ?: 0,
                losses = row?.losses ?: 0,
                winPct = row?.winPct ?: 0,
                streak = row?.lastForm?.map(Char::toString).orEmpty(),
                earned = row?.totalWon ?: BigDecimal.ZERO,
                avgStake = row?.avgStake,
                presence = presence.of(user.id),
                currentGameId = presence.visiblePlaying[user.id],
                following = user.id in followed,
                canChallenge = (challengePolicies[user.id] ?: AudiencePolicy.EVERYONE)
                    .allows(isSelf = false, isFriend = user.id in presence.friendIds),
            )
        }

        return PlayersResponseDto(page = dtoPage)
    }

    /**
     * Headline counts for the players header and the lobby's live strip.
     *
     * `online` is counted by the Online filter's own query over the presence
     * sets this [viewerId] may see, the viewer included — so it cannot drift
     * from the list that filter shows, disabled and service accounts included.
     * It costs what a page of the board costs: one presence resolution and one
     * `count` over an id list no longer than the connected players. Not cached,
     * because it is per viewer.
     */
    fun getStats(viewerId: Long?): PlayersStatsDto {
        val presence = resolvePresence(viewerId)
        val onSite = presence.visibleOnline + presence.visibleIdle
        val online = if (onSite.isEmpty()) {
            0
        } else {
            userRepository.count(PlayerSpecifications.matching(ON_SITE, emptySet(), onSite, emptySet())).toInt()
        }

        return PlayersStatsDto(
            total = userRepository.countVisible(),
            online = online,
            gamesPlaying = gameRepository.countRunning(inProgressStatuses),
            lobbyOpen = lobbyRepository.countByTypeAndStatus(GameType.PUBLIC, LobbyGameStatus.WAIT),
        )
    }

    /**
     * Who is playing, online and idle, as this viewer is allowed to see it.
     *
     * Presence isn't a stored column: "playing" comes from in-progress games,
     * "online" and "idle" from live STOMP sessions split on whether anything has
     * arrived from them lately. A connected player at a board reads as PLAYING,
     * so the other two are connected-minus-playing.
     *
     * The privacy gate is deliberately asymmetric. ONLINE and IDLE honour each
     * player's `onlineVisibility` (default FRIENDS) against the viewer — a hidden
     * player is dropped from the sets, which drive BOTH the per-row presence AND
     * the status filter, so they cannot leak through the filter while reading
     * OFFLINE in the row. PLAYING is not gated: "this account is in a game right
     * now, with this nickname, at this board" is already world-readable through
     * `GET /games/live` and `/topic/games/live`, so hiding it here would buy no
     * privacy and would instead make the In-game filter, the Watch action and the
     * gold dot return nothing at all for the anonymous majority of this page.
     */
    private fun resolvePresence(viewerId: Long?): ResolvedPresence {
        val playing = gameRepository.findPlayingSeats(inProgressStatusNames)
            .associate { it.userId to it.gameId }
        val connected = onlinePresenceService.onlineUserIds() - playing.keys
        val active = onlinePresenceService.activeUserIds(Instant.now(clock).minus(presenceProperties.idleAfter))
        val online = connected intersect active
        val idle = connected - active

        val friendIds = if (viewerId == null) {
            emptySet()
        } else {
            friendRepository.findAcceptedFriendIds(viewerId).toSet()
        }
        val gatedIds = online + idle
        val onlineVisibility = if (gatedIds.isEmpty()) {
            emptyMap()
        } else {
            userSettingsRepository.findByUserIdIn(gatedIds).associate { it.userId to it.onlineVisibility }
        }

        fun visible(userId: Long): Boolean =
            (onlineVisibility[userId] ?: AudiencePolicy.FRIENDS)
                .allows(isSelf = userId == viewerId, isFriend = userId in friendIds)

        return ResolvedPresence(
            visiblePlaying = playing,
            visibleOnline = online.filterTo(mutableSetOf(), ::visible),
            visibleIdle = idle.filterTo(mutableSetOf(), ::visible),
            friendIds = friendIds,
        )
    }

    private data class ResolvedPresence(
        /** Playing player → the board they are at. Ungated; see [resolvePresence]. */
        val visiblePlaying: Map<Long, String>,
        val visibleOnline: Set<Long>,
        val visibleIdle: Set<Long>,
        val friendIds: Set<Long>,
    ) {
        fun of(userId: Long?): PlayerPresence = when (userId) {
            null -> PlayerPresence.OFFLINE
            in visiblePlaying -> PlayerPresence.PLAYING
            in visibleOnline -> PlayerPresence.ONLINE
            in visibleIdle -> PlayerPresence.IDLE
            else -> PlayerPresence.OFFLINE
        }
    }

    private companion object {
        /** The Online status filter and nothing else, for counting what it lists. */
        val ON_SITE =
            PlayerFilter(
                ratingMin = null,
                ratingMax = null,
                country = null,
                search = null,
                playing = false,
                online = true,
                idle = false,
                titles = emptyList(),
                speeds = emptyList(),
                stakes = emptyList(),
                categoryVariant = null,
                categorySpeed = null,
            )
    }
}
