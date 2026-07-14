package com.playchess2earn.chess.user

import com.playchess2earn.chess.seo.SeoProfile
import com.playchess2earn.chess.seo.SeoUserProvider
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component


/**
 * Supplies the `seo` module's public-profile view from the `user` module, so
 * `seo` stays free of a dependency on `user` (inverting what would otherwise be
 * a module cycle — same pattern as [UserGameStatsAdapter]).
 */
@Component
class SeoUserAdapter(
    private val userRepository: UserRepository,
    private val userGameStatsProvider: UserGameStatsProvider,
) : SeoUserProvider {
    override fun profileByNickname(nickname: String): SeoProfile? {
        val user = userRepository.findByNickname(nickname) ?: return null

        val gamesCompleted = user.id?.let { userGameStatsProvider.statsFor(it).gamesCompleted } ?: 0

        return SeoProfile(
            nickname = user.nickname,
            rating = user.rating,
            bio = user.bio,
            country = user.country,
            avatarUrl = user.avatarUrl,
            gamesCompleted = gamesCompleted,
            joinedAt = user.createdAt?.toInstant(),
        )
    }

    override fun enabledNicknames(page: Int, size: Int): List<String> =
        userRepository.findEnabledNicknames(PageRequest.of(page, size))

    override fun countEnabled(): Long = userRepository.countByEnabledTrue()
}
