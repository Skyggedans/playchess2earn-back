package com.playchess2earn.chess.user

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * The replica race against a real Postgres: two replicas plan the same
 * creation, one commits first, the other's INSERT hits the unique key at its
 * own commit. That violation must cost the loser nothing — not the account
 * (the winner wrote it) and not the other accounts in the same plan. A
 * stubbed repository cannot throw at commit time; only the database can.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ServiceAccountProvisionerRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    private val encoder =
        object : PasswordEncoder {
            override fun encode(rawPassword: CharSequence) = "plain:$rawPassword"

            override fun matches(
                rawPassword: CharSequence,
                encodedPassword: String,
            ) = encodedPassword == "plain:$rawPassword"
        }

    @AfterEach
    fun cleanUp() {
        listOf(WHITE, BLACK).mapNotNull(users::findByEmailIgnoringCase).forEach(users::delete)
    }

    @Test
    fun `losing the race to the other replica costs neither the account nor the others in the plan`() {
        val provisioner =
            ServiceAccountProvisioner(
                users,
                encoder,
                ServiceAccountsProperties(listOf("$WHITE:Wh1te-Pass-word!", "$BLACK:Bl4ck-Pass-word!")),
                transactionManager,
            )
        val plan = provisioner.plan()

        assertThat(plan.changes.map { it.key }).containsExactly(WHITE, BLACK)

        // The other replica wins canary-white between this replica's plan and
        // its write (under a nickname of its own, so the collision is the key's).
        users.save(
            User(
                email = WHITE,
                nickname = "canary-white-other",
                password = "plain:Wh1te-Pass-word!",
                provider = AuthProvider.LOCAL,
                roles = listOf(UserRole.USER, UserRole.SERVICE),
                enabled = true,
                emailConfirmedAt = Date(),
                onboardingCompletedAt = Date(),
            ),
        )

        provisioner.apply(plan)

        assertThat(users.findByEmailIgnoringCase(WHITE)?.nickname).isEqualTo("canary-white-other")
        assertThat(users.findByEmailIgnoringCase(BLACK)?.roles).containsExactlyInAnyOrder(UserRole.USER, UserRole.SERVICE)
    }

    private companion object {
        const val WHITE = "canary-white@pc2e.local"
        const val BLACK = "canary-black@pc2e.local"
    }
}
