package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Component

/** The backer badge written onto the account row, where every surface reads it (EG-877). */
@Component
class UserBackerBadgeWriter(
    private val users: UserRepository,
) : BackerBadgeWriter {
    override fun write(
        userId: Long,
        label: String?,
        icon: String?,
    ) {
        users.updateBackerBadge(userId, label, icon)
    }
}

/** An account's nickname for the backers wall's profile link. */
@Component
class UserBackerNicknames(
    private val users: UserRepository,
) : BackerNicknames {
    override fun nicknameOf(userId: Long): String? = users.findById(userId).orElse(null)?.nickname
}
