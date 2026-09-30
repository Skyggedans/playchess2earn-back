package com.playchess2earn.chess.user

import com.playchess2earn.chess.backfill.Backfill
import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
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
 * A [Backfill]: the plan names each account that needs creating or repairing
 * (facts only — never the password), and applying it writes exactly those. A
 * dry run therefore shows what a rotated SERVICE_ACCOUNTS would do.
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
    transactionManager: PlatformTransactionManager,
) : Backfill {
    /**
     * One account, one transaction. The orchestrator applies a plan in a single
     * transaction; here that would let one replica's lost race poison the whole
     * write, so each account commits on its own — the violation the loser gets
     * is the expected outcome, caught per account.
     */
    private val ownTransaction =
        TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    override val name = "serviceaccounts"

    /**
     * What each configured account needs: nothing, a creation, or a repair. The
     * plan carries the facts of the row — roles, switches, whether the password
     * is the configured one — never the password itself.
     */
    override fun plan(): Plan {
        val accounts = configured()
        val changes = accounts.mapNotNull(::changeFor)

        return Plan(changes, accounts.size)
    }

    override fun apply(plan: Plan): List<Change> {
        val configured = configured().associateBy { it.email }

        plan.changes.forEach { change ->
            configured[change.key]?.let { provision(it, isNew = change.before[EXISTS] == false) }
        }

        return plan.changes
    }

    private fun configured(): List<Account> =
        properties.accounts
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { entry ->
                parse(entry).also { if (it == null) log.error("Service account entry is not email:password; skipped") }
            }

    private fun changeFor(account: Account): Change? {
        val existing = userRepository.findByEmailIgnoringCase(account.email)

        if (existing == null) {
            val holder = userRepository.findByNickname(account.nickname)

            if (holder != null) {
                log.error("Service account {} not created: nickname {} belongs to user {}", account.email, account.nickname, holder.id)

                return null
            }

            return Change(
                key = account.email,
                before = mapOf(EXISTS to false),
                after = inOrder(password = "set"),
            )
        }

        val hasPassword = existing.hasPassword(account)

        if (existing.isInOrder(hasPassword)) return null

        return Change(
            key = account.email,
            before =
                mapOf(
                    EXISTS to true,
                    ROLES to existing.roles.map { it.name },
                    ENABLED to existing.enabled,
                    CONFIRMED to (existing.emailConfirmedAt != null),
                    ONBOARDED to (existing.onboardingCompletedAt != null),
                    PASSWORD to if (hasPassword) "configured" else "other",
                ),
            after = inOrder(password = if (hasPassword) "kept" else "rotated"),
        )
    }

    private fun inOrder(password: String): Map<String, Any?> =
        mapOf(
            EXISTS to true,
            ROLES to listOf(UserRole.USER.name, UserRole.SERVICE.name),
            ENABLED to true,
            CONFIRMED to true,
            ONBOARDED to true,
            PASSWORD to password,
        )

    private fun User.hasPassword(account: Account) = password?.let { passwordEncoder.matches(account.password, it) } == true

    private fun User.isInOrder(hasPassword: Boolean): Boolean =
        hasPassword &&
            (roles + listOf(UserRole.USER, UserRole.SERVICE)).distinct().size == roles.size &&
            enabled &&
            emailConfirmedAt != null &&
            onboardingCompletedAt != null

    /** Writes what the plan said — a creation, or a repair of the row as it is now. */
    private fun provision(
        account: Account,
        isNew: Boolean,
    ) {
        try {
            ownTransaction.executeWithoutResult {
                if (isNew) {
                    create(account)
                } else {
                    userRepository.findByEmailIgnoringCase(account.email)?.let { bringInOrder(it, account) }
                }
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
        val hasPassword = user.hasPassword(account)
        val roles = (user.roles + listOf(UserRole.USER, UserRole.SERVICE)).distinct()

        if (user.isInOrder(hasPassword)) return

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

        val typed = entry.substring(0, colon).trim()
        val password = entry.substring(colon + 1)
        // The nickname keeps the case it was typed in; the address is stored
        // the way every other one is.
        val nickname = typed.substringBefore('@')
        val email = normalizedEmail(typed)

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
        const val EXISTS = "exists"
        const val ROLES = "roles"
        const val ENABLED = "enabled"
        const val CONFIRMED = "confirmed"
        const val ONBOARDED = "onboarded"
        const val PASSWORD = "password"
    }
}
