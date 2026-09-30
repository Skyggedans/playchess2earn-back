package com.playchess2earn.chess.user

import com.playchess2earn.chess.backfill.Plan
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import java.util.Date

/**
 * The accounts the platform runs for itself — the deploy canary's two
 * players — come from one environment variable and exist by the time the
 * first request is served. Nothing else creates a confirmed account without
 * a mailbox, and nothing else may.
 */
class ServiceAccountProvisionerTest {
    private val userRepository = mock(UserRepository::class.java)

    private val passwordEncoder =
        mock(PasswordEncoder::class.java).also {
            given(it.encode(anyString())).willAnswer { "bcrypt(${it.getArgument<String>(0)})" }
        }

    private val transactionManager =
        mock(PlatformTransactionManager::class.java).also {
            given(it.getTransaction(any())).willReturn(mock(TransactionStatus::class.java))
        }

    private fun provisioner(vararg accounts: String) =
        ServiceAccountProvisioner(userRepository, passwordEncoder, ServiceAccountsProperties(accounts.toList()), transactionManager)

    private fun saved(): List<User> {
        @Suppress("UNCHECKED_CAST")
        val captor = ArgumentCaptor.forClass(User::class.java) as ArgumentCaptor<User>

        verify(userRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture())

        return captor.allValues
    }

    private fun <T> nn(value: T?): T = value!!

    /** Plan, then apply the plan — what the backfill orchestrator does at boot. */
    private fun ServiceAccountProvisioner.provision() {
        apply(plan())
    }

    @Test
    fun `an account that does not exist is created confirmed, enabled and onboarded`() {
        given(userRepository.save(any(User::class.java))).willAnswer { it.getArgument<User>(0) }

        provisioner("canary-white@pc2e.local:Wh1te-Pass-word!").provision()

        val user = saved().single()

        assertThat(user.email).isEqualTo("canary-white@pc2e.local")
        assertThat(user.nickname).isEqualTo("canary-white")
        assertThat(user.password).isEqualTo("bcrypt(Wh1te-Pass-word!)")
        assertThat(user.provider).isEqualTo(AuthProvider.LOCAL)
        assertThat(user.roles).containsExactlyInAnyOrder(UserRole.USER, UserRole.SERVICE)
        assertThat(user.enabled).isTrue()
        assertThat(user.emailConfirmedAt).isNotNull()
        assertThat(user.onboardingCompletedAt).isNotNull()
    }

    @Test
    fun `an address typed in capitals is stored lower-cased and keeps its nickname`() {
        given(userRepository.save(any(User::class.java))).willAnswer { it.getArgument<User>(0) }

        provisioner("Canary-White@PC2E.local:Wh1te-Pass-word!").provision()

        val user = saved().single()

        assertThat(user.email).isEqualTo("canary-white@pc2e.local")
        assertThat(user.nickname).isEqualTo("Canary-White")
    }

    @Test
    fun `a password with a colon in it is taken whole`() {
        given(userRepository.save(any(User::class.java))).willAnswer { it.getArgument<User>(0) }

        provisioner("canary-black@pc2e.local:a:b:c").provision()

        assertThat(saved().single().password).isEqualTo("bcrypt(a:b:c)")
    }

    @Test
    fun `an existing account gets the new password and the marker, and keeps what it had`() {
        val existing =
            User(
                id = 7L,
                email = "canary-white@pc2e.local",
                nickname = "canary-white",
                password = "bcrypt(old)",
                provider = AuthProvider.LOCAL,
                roles = listOf(UserRole.USER),
                enabled = false,
                country = "UA",
                rating = 1700,
            )

        given(userRepository.findByEmailIgnoringCase("canary-white@pc2e.local")).willReturn(existing)
        given(userRepository.save(any(User::class.java))).willAnswer { it.getArgument<User>(0) }

        provisioner("canary-white@pc2e.local:new-pass-word").provision()

        val user = saved().single()

        assertThat(user.id).isEqualTo(7L)
        assertThat(user.password).isEqualTo("bcrypt(new-pass-word)")
        assertThat(user.roles).containsExactlyInAnyOrder(UserRole.USER, UserRole.SERVICE)
        assertThat(user.enabled).isTrue()
        assertThat(user.emailConfirmedAt).isNotNull()
        assertThat(user.country).isEqualTo("UA")
        assertThat(user.rating).isEqualTo(1700)
    }

    @Test
    fun `an account that is already in order is left alone`() {
        val inOrder =
            User(
                id = 7L,
                email = "canary-white@pc2e.local",
                nickname = "canary-white",
                password = "bcrypt(pass-word)",
                provider = AuthProvider.LOCAL,
                roles = listOf(UserRole.USER, UserRole.SERVICE),
                enabled = true,
                emailConfirmedAt = Date(),
                onboardingCompletedAt = Date(),
            )

        given(userRepository.findByEmailIgnoringCase("canary-white@pc2e.local")).willReturn(inOrder)
        given(passwordEncoder.matches("pass-word", "bcrypt(pass-word)")).willReturn(true)

        provisioner("canary-white@pc2e.local:pass-word").provision()

        verify(userRepository, never()).save(any(User::class.java))
    }

    @Test
    fun `nothing configured, nothing touched`() {
        provisioner().provision()

        verify(userRepository, never()).save(any(User::class.java))
        verify(userRepository, never()).findByEmailIgnoringCase(anyString())
    }

    @Test
    fun `a nickname somebody else holds is not taken over`() {
        given(userRepository.findByNickname("canary-white"))
            .willReturn(User(id = 99L, email = "someone@example.com", nickname = "canary-white", roles = listOf(UserRole.USER)))

        provisioner("canary-white@pc2e.local:pass-word").provision()

        verify(userRepository, never()).save(any(User::class.java))
    }

    @Test
    fun `a malformed entry is skipped and the rest are provisioned`() {
        given(userRepository.save(any(User::class.java))).willAnswer { it.getArgument<User>(0) }

        provisioner("no-colon-here", "canary-black@pc2e.local:pass-word").provision()

        assertThat(saved().map { it.email }).containsExactly("canary-black@pc2e.local")
    }

    @Test
    fun `losing the race to the other replica is not a failure`() {
        given(userRepository.save(any(User::class.java))).willThrow(DataIntegrityViolationException("users_email_key"))

        provisioner("canary-white@pc2e.local:pass-word", "canary-black@pc2e.local:pass-word").provision()

        verify(userRepository, org.mockito.Mockito.times(2)).save(any(User::class.java))
    }

    @Test
    fun `the plan names the facts of the account and never the password`() {
        val existing =
            User(
                id = 7L,
                email = "canary-white@pc2e.local",
                nickname = "canary-white",
                password = "bcrypt(old)",
                provider = AuthProvider.LOCAL,
                roles = listOf(UserRole.USER),
                enabled = false,
            )

        given(userRepository.findByEmailIgnoringCase("canary-white@pc2e.local")).willReturn(existing)

        val plan = provisioner("canary-white@pc2e.local:new-pass-word", "canary-black@pc2e.local:Bl4ck-Pass-word!").plan()

        assertThat(plan.examined).isEqualTo(2)
        assertThat(plan.changes.map { it.key }).containsExactly("canary-white@pc2e.local", "canary-black@pc2e.local")
        assertThat(plan.changes[0].before).containsEntry("exists", true).containsEntry("enabled", false).containsEntry("password", "other")
        assertThat(plan.changes[0].after).containsEntry("enabled", true).containsEntry("password", "rotated")
        assertThat(plan.changes[1].before).containsEntry("exists", false)
        assertThat(plan.changes[1].after).containsEntry("password", "set")

        val everything = plan.changes.flatMap { it.before.values + it.after.values }.map { it.toString() }
        assertThat(everything).noneMatch { it.contains("pass-word", ignoreCase = true) || it.contains("bcrypt") }
        verify(userRepository, never()).save(any(User::class.java))
    }

    @Test
    fun `an account already in order is not in the plan`() {
        val inOrder =
            User(
                id = 7L,
                email = "canary-white@pc2e.local",
                nickname = "canary-white",
                password = "bcrypt(pass-word)",
                provider = AuthProvider.LOCAL,
                roles = listOf(UserRole.USER, UserRole.SERVICE),
                enabled = true,
                emailConfirmedAt = Date(),
                onboardingCompletedAt = Date(),
            )

        given(userRepository.findByEmailIgnoringCase("canary-white@pc2e.local")).willReturn(inOrder)
        given(passwordEncoder.matches("pass-word", "bcrypt(pass-word)")).willReturn(true)

        val plan = provisioner("canary-white@pc2e.local:pass-word").plan()

        assertThat(plan.changes).isEmpty()
        assertThat(plan.examined).isEqualTo(1)
    }

    @Test
    fun `each account is written in a transaction of its own`() {
        // The orchestrator applies a plan in one transaction; a lost race on
        // one account must not poison the others, so each commits alone.
        given(userRepository.save(any(User::class.java))).willAnswer { it.getArgument<User>(0) }

        provisioner("canary-white@pc2e.local:Wh1te-Pass-word!", "canary-black@pc2e.local:Bl4ck-Pass-word!").provision()

        val definitions = ArgumentCaptor.forClass(TransactionDefinition::class.java)
        verify(transactionManager, org.mockito.Mockito.times(2)).getTransaction(definitions.capture())
        assertThat(definitions.allValues.map { it.propagationBehavior }).containsOnly(TransactionDefinition.PROPAGATION_REQUIRES_NEW)
    }

    @Test
    fun `nothing configured plans nothing`() {
        assertThat(provisioner().plan()).isEqualTo(Plan.NOTHING)
        verify(userRepository, never()).findByEmailIgnoringCase(anyString())
    }
}
