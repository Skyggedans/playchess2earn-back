package com.playchess2earn.chess.user

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import java.util.Date

/**
 * Makes the accounts in [ServiceAccountsProperties] exist, confirmed and
 * enabled, before the first request is served — the deploy canary logs in
 * with them the moment the replica is ready.
 *
 * Idempotent and self-healing: a missing account is created; an existing one
 * gets the configured password (rotating the variable rotates the password),
 * the [UserRole.SERVICE] marker next to [UserRole.USER], and the switches a
 * login needs; one already in order is not written at all. Everything else
 * on the row — country, rating, avatar — is left as it is.
 *
 * Nothing here sends an e-mail or publishes an event: these accounts have no
 * mailbox and no owner to welcome. A nickname held by somebody else is
 * refused, not taken over. Two replicas booting together race on the create;
 * the loser's unique-key violation is the expected outcome, not a failure,
 * and each account is its own write so one bad entry cannot take the others
 * down with it.
 */
@Component
class ServiceAccountProvisioner(
    private val userRepository: UserRepository,
    private val passwordEncoder: PasswordEncoder,
    private val properties: ServiceAccountsProperties,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        properties.accounts
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach(::provision)
    }

    private fun provision(entry: String) {
        val account = parse(entry)

        if (account == null) {
            log.error("Service account entry is not email:password; skipped")

            return
        }

        val existing = userRepository.findByEmail(account.email)

        try {
            if (existing == null) {
                create(account)
            } else {
                bringInOrder(existing, account)
            }
        } catch (e: DataIntegrityViolationException) {
            // The other replica got there first; the row it wrote is the one we wanted.
            log.info("Service account {} was provisioned by another replica", account.email)
        }
    }

    private fun create(account: Account) {
        val holder = userRepository.findByNickname(account.nickname)

        if (holder != null) {
            log.error(
                "Service account {} not created: nickname {} belongs to user {}",
                account.email,
                account.nickname,
                holder.id,
            )

            return
        }

        val saved =
            userRepository.save(
                User(
                    email = account.email,
                    nickname = account.nickname,
                    password = passwordEncoder.encode(account.password),
                    provider = AuthProvider.LOCAL,
                    roles = listOf(UserRole.USER, UserRole.SERVICE),
                    enabled = true,
                    emailConfirmedAt = Date(),
                    // No wizard for an account nobody sits behind.
                    onboardingCompletedAt = Date(),
                ),
            )

        log.info("Provisioned service account {} ({})", saved.nickname, saved.email)
    }

    private fun bringInOrder(
        user: User,
        account: Account,
    ) {
        val hasPassword = user.password?.let { passwordEncoder.matches(account.password, it) } == true
        val roles = (user.roles + listOf(UserRole.USER, UserRole.SERVICE)).distinct()

        val isInOrder =
            hasPassword &&
                roles.size == user.roles.size &&
                user.enabled &&
                user.emailConfirmedAt != null &&
                user.onboardingCompletedAt != null

        if (isInOrder) return

        val saved =
            userRepository.save(
                user.copy(
                    password = if (hasPassword) user.password else passwordEncoder.encode(account.password),
                    roles = roles,
                    enabled = true,
                    emailConfirmedAt = user.emailConfirmedAt ?: Date(),
                    onboardingCompletedAt = user.onboardingCompletedAt ?: Date(),
                ),
            )

        log.info("Brought service account {} ({}) in order", saved.nickname, saved.email)
    }

    private fun parse(entry: String): Account? {
        val colon = entry.indexOf(':')

        if (colon <= 0 || colon == entry.lastIndex) return null

        val email = entry.substring(0, colon).trim()
        val password = entry.substring(colon + 1)
        val nickname = email.substringBefore('@')

        if (!email.contains('@') || nickname.isEmpty()) return null

        return Account(email, nickname, password)
    }

    private data class Account(
        val email: String,
        val nickname: String,
        val password: String,
    )

    private companion object {
        private val log = LoggerFactory.getLogger(ServiceAccountProvisioner::class.java)
    }
}
