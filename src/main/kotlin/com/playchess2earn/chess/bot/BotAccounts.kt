package com.playchess2earn.chess.bot

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.isBot
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.util.Date

/**
 * The bots' accounts (EG-882), one per [BotLevel], opened the first time the
 * level is played.
 *
 * [UserRole.BOT] next to [UserRole.USER], enabled and onboarded, rated at the
 * level's strength. No password and no provider, so nobody can sign in as a
 * bot; no confirmed address, so no mail is ever sent to one. A nickname a
 * human already holds is never taken over: the level refuses to play
 * instead, loudly. Two replicas opening the same account race on the unique
 * nickname; the loser reads the row the winner wrote.
 */
@Component
class BotAccounts(
    private val userRepository: UserRepository,
    transactionManager: PlatformTransactionManager,
) {
    /** Its own transaction, so a lost race rolls back nothing of the caller's. */
    private val ownTransaction =
        TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    fun account(level: BotLevel): User {
        existing(level)?.let { return it }

        return try {
            val opened = ownTransaction.execute { userRepository.saveAndFlush(newBot(level)) }

            log.info("Opened the bot account {} ({})", level.nickname, level)

            opened ?: throw IllegalStateException("Bot account ${level.nickname} was not saved")
        } catch (e: DataIntegrityViolationException) {
            existing(level) ?: throw e
        }
    }

    private fun existing(level: BotLevel): User? {
        val user = userRepository.findByNickname(level.nickname) ?: return null

        check(user.isBot) { "The nickname ${level.nickname} belongs to a player, not a bot" }

        return user
    }

    private fun newBot(level: BotLevel): User =
        User(
            email = "${level.nickname}$EMAIL_DOMAIN",
            nickname = level.nickname,
            roles = listOf(UserRole.USER, UserRole.BOT),
            enabled = true,
            rating = level.rating,
            onboardingCompletedAt = Date(),
        )

    private companion object {
        private val log = LoggerFactory.getLogger(BotAccounts::class.java)

        /** `.invalid` (RFC 2606): an address no mail can ever reach. */
        const val EMAIL_DOMAIN = "@bots.playinchess.invalid"
    }
}
