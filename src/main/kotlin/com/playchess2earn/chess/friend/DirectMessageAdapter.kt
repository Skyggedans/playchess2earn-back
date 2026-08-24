package com.playchess2earn.chess.friend

import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.privacy.DirectMessagePort
import com.playchess2earn.chess.shared.privacy.DirectMessageRefusal
import org.springframework.stereotype.Component

/**
 * Answers `chat`'s question about who may message whom, from the two things
 * only this side of the app knows: the recipient's `messagePolicy` and whether
 * the pair are friends.
 *
 * Following is deliberately not consent. It is one-directional and unconfirmed,
 * so treating it as permission would let anybody message anybody by following
 * them first.
 */
@Component
class DirectMessageAdapter(
    private val userSettingsRepository: UserSettingsRepository,
    private val friendRepository: FriendRepository,
) : DirectMessagePort {
    override fun messageRefusal(fromUserId: Long, toUserId: Long): DirectMessageRefusal? {
        if (fromUserId == toUserId) {
            return DirectMessageRefusal(ApiErrorCode.DM_NOT_ALLOWED, "You cannot message yourself")
        }

        // FRIENDS when the row is missing, matching the entity default — not
        // EVERYONE, which is `challengePolicyFor`'s default and would silently
        // open every account that has never opened Settings.
        val policy = userSettingsRepository.findByUserId(toUserId)?.messagePolicy ?: AudiencePolicy.FRIENDS
        val isFriend = friendRepository.findEdge(fromUserId, toUserId)?.status == FriendshipStatus.ACCEPTED

        if (policy.allows(isSelf = false, isFriend = isFriend)) return null

        return DirectMessageRefusal(
            ApiErrorCode.DM_NOT_ALLOWED,
            "This player only accepts messages from friends",
        )
    }
}
