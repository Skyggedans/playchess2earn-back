package com.playchess2earn.chess.player

import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.friend.FriendRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.player.dto.PlayerDto
import com.playchess2earn.chess.player.dto.PlayersResponseDto
import com.playchess2earn.chess.player.dto.PlayersStatsDto
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.shared.rating.PlayerTitle
import com.playchess2earn.chess.user.UserRepository
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service


@Service
class PlayerService(
    private val userRepository: UserRepository,
    private val gameRepository: GameRepository,
    private val followRepository: FollowRepository,
    private val friendRepository: FriendRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val playerStatsRepository: PlayerStatsRepository,
    private val onlinePresenceService: OnlinePresenceService,
) {
    private val inProgressStatusNames = GameStatus.entries.filter { it.isInProgress }.map { it.name }
    private val finishedStatusNames = GameStatus.FINISHED.map { it.name }

    /**
     * A page of the players leaderboard for [filter]. Defaults to highest headline
     * rating first when the request carries no sort. When the rating-type bar
     * picks a category, the page is re-sorted by that category's rating (unless
     * the request explicitly sorts by "Newest"). [viewerId] (the signed-in user,
     * if any) drives the per-row `following` flag.
     */
    fun getPlayers(viewerId: Long?, pageable: Pageable, filter: PlayerFilter): PlayersResponseDto {
        val categoryVariant = filter.categoryVariant
        val categorySpeed = filter.categorySpeed
        val hasCategory = categoryVariant != null || categorySpeed != null
        // "Newest" (an explicit createdAt sort) wins over the category rating sort.
        val orderByCategory = hasCategory && pageable.sort.getOrderFor("createdAt") == null

        // Presence isn't a stored column: "playing" comes from in-progress games,
        // "online" from live STOMP sessions. A connected player who is in a game
        // reads as PLAYING, so "online" is connected-minus-playing.
        val playingIds = gameRepository.findPlayingUserIds(inProgressStatusNames).toSet()
        val onlineIds = onlinePresenceService.onlineUserIds() - playingIds

        // Online-status privacy: gate live presence by each present user's
        // onlineVisibility (default FRIENDS) against the viewer. A hidden user is
        // dropped from the visible online/playing sets, which drive BOTH the
        // per-row presence AND the status=online/playing filter (so a hidden user
        // can't leak through the filter while reading OFFLINE in the row).
        val friendIds = if (viewerId == null) {
            emptySet()
        } else {
            friendRepository.findAcceptedFriendIds(viewerId).toSet()
        }
        val presenceIds = playingIds + onlineIds
        val onlineVisibility = if (presenceIds.isEmpty()) {
            emptyMap()
        } else {
            userSettingsRepository.findByUserIdIn(presenceIds).associate { it.userId to it.onlineVisibility }
        }

        fun presenceVisible(userId: Long): Boolean =
            (onlineVisibility[userId] ?: AudiencePolicy.FRIENDS)
                .allows(isSelf = userId == viewerId, isFriend = userId in friendIds)

        val visiblePlayingIds = playingIds.filter(::presenceVisible).toSet()
        val visibleOnlineIds = onlineIds.filter(::presenceVisible).toSet()

        val spec = PlayerSpecifications.matching(filter, visiblePlayingIds, visibleOnlineIds).let {
            if (orderByCategory) {
                it.and(PlayerSpecifications.orderByCategoryRating(categoryVariant, categorySpeed))
            } else {
                it
            }
        }
        // The category ordering lives in the spec, so pass an unsorted Pageable in
        // that case — otherwise Spring Data's own ORDER BY would overwrite it.
        val effective = when {
            orderByCategory -> PageRequest.of(pageable.pageNumber, pageable.pageSize)
            pageable.sort.isSorted -> pageable
            else -> PageRequest.of(pageable.pageNumber, pageable.pageSize, Sort.by(Sort.Direction.DESC, "rating"))
        }

        val page = userRepository.findAll(spec, effective)
        val ids = page.content.mapNotNull { it.id }

        val stats = if (ids.isEmpty()) {
            emptyMap()
        } else {
            playerStatsRepository.aggregateFor(ids, finishedStatusNames).associateBy { it.userId }
        }
        val trends = if (ids.isEmpty()) {
            emptyMap()
        } else {
            playerStatsRepository.latestTrendFor(ids, finishedStatusNames).associate { it.userId to it.delta }
        }
        val streaks = if (ids.isEmpty()) {
            emptyMap()
        } else {
            playerStatsRepository.latestFormFor(ids, finishedStatusNames)
                .groupBy { it.userId }
                // Query is most-recent-first; reverse so the DTO is oldest→newest.
                .mapValues { (_, rows) -> rows.map { it.result }.reversed() }
        }
        val followed = if (viewerId == null || ids.isEmpty()) {
            emptySet()
        } else {
            followRepository.findFollowedIds(viewerId, ids).toSet()
        }
        // Challenge-privacy per player (missing row → EVERYONE); friendIds is
        // resolved above for the presence gating.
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
            val games = row?.games?.toInt() ?: 0
            val wins = row?.wins?.toInt() ?: 0

            PlayerDto(
                id = user.id!!,
                nickname = user.nickname,
                avatarUrl = user.avatarUrl,
                country = user.country,
                rating = if (hasCategory) user.id?.let { categoryRatings[it] } else user.rating,
                trend = user.id?.let { trends[it] } ?: 0,
                title = PlayerTitle.of(user.rating)?.name,
                joinedAt = user.createdAt?.time,
                games = games,
                wins = wins,
                draws = row?.draws?.toInt() ?: 0,
                losses = row?.losses?.toInt() ?: 0,
                winPct = if (games > 0) (wins * 100 + games / 2) / games else 0,
                streak = user.id?.let { streaks[it] } ?: emptyList(),
                presence = when (user.id) {
                    in visiblePlayingIds -> PlayerPresence.PLAYING
                    in visibleOnlineIds -> PlayerPresence.ONLINE
                    else -> PlayerPresence.OFFLINE
                },
                following = user.id in followed,
                canChallenge = (challengePolicies[user.id] ?: AudiencePolicy.EVERYONE)
                    .allows(isSelf = false, isFriend = user.id in friendIds),
            )
        }

        return PlayersResponseDto(page = dtoPage)
    }

    /** Headline counts for the leaderboard hero: total active players and how many are connected right now. */
    fun getStats(): PlayersStatsDto = PlayersStatsDto(
        total = userRepository.countByEnabledTrue(),
        online = onlinePresenceService.onlineUserIds().size,
    )
}
