package com.playchess2earn.chess.user

import com.playchess2earn.chess.session.AccountStatusProvider
import org.springframework.stereotype.Component

/**
 * Answers the `session` module's [AccountStatusProvider] from the `user`
 * module, so `session` stays free of a dependency on `user` (inverting what
 * would otherwise be a module cycle -- same pattern as [SeoUserAdapter]).
 */
@Component
class AccountStatusAdapter(
    private val userRepository: UserRepository,
) : AccountStatusProvider {
    override fun isOpen(userId: Long): Boolean = userRepository.findById(userId).map { it.enabled }.orElse(false)
}
