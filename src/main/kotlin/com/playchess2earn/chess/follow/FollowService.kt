package com.playchess2earn.chess.follow

import com.playchess2earn.chess.follow.dto.FollowedUserDto
import com.playchess2earn.chess.shared.event.FollowedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


@Service
class FollowService(
    private val followRepository: FollowRepository,
    private val userRepository: UserRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * [viewer] starts following [targetId]. Idempotent: a duplicate follow is a
     * no-op and does not re-notify. Following yourself is rejected.
     */
    @Transactional
    fun follow(viewer: User, targetId: Long) {
        if (viewer.id == targetId) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Cannot follow yourself")
        }

        val target = userRepository.findById(targetId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "User not found")
        }

        if (followRepository.existsByFollowerIdAndFolloweeId(viewer.id!!, targetId)) {
            return
        }

        val follow = followRepository.save(Follow(follower = viewer, followee = target))

        eventPublisher.publishEvent(FollowedEvent(viewer.id!!, targetId, follow.id))
    }

    /** [viewer] stops following [targetId]. Idempotent: a no-op if not following. */
    @Transactional
    fun unfollow(viewer: User, targetId: Long) {
        followRepository.deleteByFollowerIdAndFolloweeId(viewer.id!!, targetId)
    }

    /** Whether [viewerId] (the signed-in user, if any) follows [userId]. */
    fun isFollowing(viewerId: Long?, userId: Long): Boolean {
        if (viewerId == null || viewerId == userId) {
            return false
        }

        return followRepository.existsByFollowerIdAndFolloweeId(viewerId, userId)
    }

    /** Everyone [followerId] follows, most recently followed first. */
    @Transactional(readOnly = true)
    fun following(followerId: Long): List<FollowedUserDto> =
        followRepository.findFollowees(followerId).map {
            FollowedUserDto(
                userId = it.id ?: 0L,
                nickname = it.nickname,
                avatarUrl = it.avatarUrl,
            )
        }

    fun followersCount(userId: Long): Int = followRepository.countByFolloweeId(userId).toInt()

    fun followingCount(userId: Long): Int = followRepository.countByFollowerId(userId).toInt()
}
