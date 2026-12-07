package com.playchess2earn.chess.user

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus

/**
 * The hand-made role changes (EG-827) against a real Postgres: the role
 * writes are native SQL on `user_roles` and the lock is an advisory one, and
 * neither exists in a stubbed repository.
 */
class UserRoleServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var changes: UserRoleChangeRepository

    @Autowired private lateinit var em: EntityManager

    private lateinit var service: UserRoleService

    private lateinit var admin: User

    private lateinit var player: User

    @BeforeEach
    fun setUp() {
        service = UserRoleService(users, changes)
        admin = user("root-admin", UserRole.USER, UserRole.ADMIN)
        player = user("Magnus", UserRole.USER)
    }

    private fun user(
        nickname: String,
        vararg roles: UserRole,
        enabled: Boolean = true,
    ): User =
        users.saveAndFlush(
            User(
                email = "${nickname.lowercase()}@example.com",
                nickname = nickname,
                provider = AuthProvider.LOCAL,
                roles = roles.toList(),
                enabled = enabled,
            ),
        )

    /** What the next request's principal would load: the row as committed, not the cached instance. */
    private fun storedRoles(user: User): List<UserRole> {
        em.flush()
        em.clear()

        return users.findById(user.id!!).get().roles
    }

    private fun refusal(call: () -> Unit): CodedApiException {
        val thrown = runCatching(call).exceptionOrNull()

        assertThat(thrown).isInstanceOf(CodedApiException::class.java)

        return thrown as CodedApiException
    }

    @Test
    fun `granting MODERATOR gives the account the role and writes one GRANT row naming the admin`() {
        val answer = service.grant(admin.id!!, player.id!!, "MODERATOR")

        assertThat(answer.roles).containsExactly(UserRole.USER, UserRole.MODERATOR)
        assertThat(answer.nickname).isEqualTo("Magnus")
        assertThat(storedRoles(player)).containsExactlyInAnyOrder(UserRole.USER, UserRole.MODERATOR)
        assertThat(changes.findAll().map { listOf<Any?>(it.actorUserId, it.targetUserId, it.role, it.action) })
            .containsExactly(listOf<Any?>(admin.id, player.id, UserRole.MODERATOR, UserRoleChangeAction.GRANT))
    }

    @Test
    fun `granting ADMIN and then revoking it leaves the account as it was, with both changes on record`() {
        service.grant(admin.id!!, player.id!!, "ADMIN")
        val answer = service.revoke(admin.id!!, player.id!!, "ADMIN")

        assertThat(answer.roles).containsExactly(UserRole.USER)
        assertThat(storedRoles(player)).containsExactly(UserRole.USER)
        assertThat(changes.findAll().map { it.action }).containsExactlyInAnyOrder(UserRoleChangeAction.GRANT, UserRoleChangeAction.REVOKE)
    }

    @Test
    fun `granting a role the account already holds changes nothing and writes no row`() {
        service.grant(admin.id!!, player.id!!, "MODERATOR")
        val answer = service.grant(admin.id!!, player.id!!, "MODERATOR")

        assertThat(answer.roles).containsExactly(UserRole.USER, UserRole.MODERATOR)
        assertThat(storedRoles(player)).containsExactlyInAnyOrder(UserRole.USER, UserRole.MODERATOR)
        assertThat(changes.count()).isEqualTo(1)
    }

    @Test
    fun `revoking a role the account does not hold changes nothing and writes no row`() {
        val answer = service.revoke(admin.id!!, player.id!!, "ADMIN")

        assertThat(answer.roles).containsExactly(UserRole.USER)
        assertThat(changes.count()).isZero()
    }

    @Test
    fun `an admin revoking another admin's ADMIN takes it away`() {
        val other = user("second-admin", UserRole.USER, UserRole.ADMIN)

        service.revoke(admin.id!!, other.id!!, "ADMIN")

        assertThat(storedRoles(other)).containsExactly(UserRole.USER)
    }

    @Test
    fun `an admin cannot revoke their own ADMIN, and nothing is written`() {
        user("second-admin", UserRole.USER, UserRole.ADMIN)

        val refusal = refusal { service.revoke(admin.id!!, admin.id!!, "ADMIN") }

        assertThat(refusal.code).isEqualTo(ApiErrorCode.ROLE_SELF_REVOKE)
        assertThat(refusal.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(storedRoles(admin)).contains(UserRole.ADMIN)
        assertThat(changes.count()).isZero()
    }

    @Test
    fun `an admin may drop their own MODERATOR`() {
        service.grant(admin.id!!, admin.id!!, "MODERATOR")
        service.revoke(admin.id!!, admin.id!!, "MODERATOR")

        assertThat(storedRoles(admin)).containsExactlyInAnyOrder(UserRole.USER, UserRole.ADMIN)
    }

    @Test
    fun `the last open admin can never be removed`() {
        // A closed account's ADMIN does not count: it can no longer sign in.
        user("closed-admin", UserRole.USER, UserRole.ADMIN, enabled = false)
        // Whatever another class left committed, this test's admin is the only
        // open one; the test's transaction rolls this back.
        em
            .createNativeQuery("delete from user_roles where roles = 'ADMIN' and user_id <> :id")
            .setParameter("id", admin.id)
            .executeUpdate()
        val closed = users.findByNickname("closed-admin")!!
        em
            .createNativeQuery("insert into user_roles (user_id, roles) values (:id, 'ADMIN')")
            .setParameter("id", closed.id)
            .executeUpdate()

        val refusal = refusal { service.revoke(player.id!!, admin.id!!, "ADMIN") }

        assertThat(refusal.code).isEqualTo(ApiErrorCode.ROLE_LAST_ADMIN)
        assertThat(refusal.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(storedRoles(admin)).contains(UserRole.ADMIN)
        assertThat(changes.count()).isZero()
    }

    @Test
    fun `a service account is never given a staff role`() {
        val canary = user("canary-white", UserRole.USER, UserRole.SERVICE)

        listOf("ADMIN", "MODERATOR").forEach { role ->
            val refusal = refusal { service.grant(admin.id!!, canary.id!!, role) }

            assertThat(refusal.code).isEqualTo(ApiErrorCode.ROLE_SERVICE_ACCOUNT)
            assertThat(refusal.statusCode).isEqualTo(HttpStatus.CONFLICT)
        }

        assertThat(storedRoles(canary)).containsExactlyInAnyOrder(UserRole.USER, UserRole.SERVICE)
        assertThat(changes.count()).isZero()
    }

    @Test
    fun `only ADMIN and MODERATOR can be changed by hand`() {
        listOf("USER", "SERVICE", "ANONYMOUS", "admin", "KING").forEach { role ->
            val grant = refusal { service.grant(admin.id!!, player.id!!, role) }
            val revoke = refusal { service.revoke(admin.id!!, player.id!!, role) }

            assertThat(grant.code).`as`(role).isEqualTo(ApiErrorCode.ROLE_NOT_GRANTABLE)
            assertThat(grant.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
            assertThat(revoke.code).`as`(role).isEqualTo(ApiErrorCode.ROLE_NOT_GRANTABLE)
        }

        assertThat(storedRoles(player)).containsExactly(UserRole.USER)
    }

    @Test
    fun `an unknown account is a 404`() {
        assertThatThrownBy { service.grant(admin.id!!, 987_654_321L, "ADMIN") }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.NOT_FOUND)
        assertThatThrownBy { service.rolesOf(987_654_321L) }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `an account's roles read as the page shows them`() {
        val answer = service.rolesOf(admin.id!!)

        assertThat(answer.userId).isEqualTo(admin.id)
        assertThat(answer.nickname).isEqualTo("root-admin")
        assertThat(answer.roles).containsExactly(UserRole.USER, UserRole.ADMIN)
    }

    @Test
    fun `the lookup finds accounts by the start of their nickname, whatever the case, exact match first`() {
        user("MagnusFan", UserRole.USER)
        user("Carlsen", UserRole.USER)

        assertThat(service.find("magnus").map { it.nickname }).containsExactly("Magnus", "MagnusFan")
        assertThat(service.find("  ").map { it.nickname }).isEmpty()
    }

    @Test
    fun `the backers filter lists only accounts wearing a backer badge, narrowed by a nickname prefix (EG-877)`() {
        val ana = user("Ana", UserRole.USER)
        val anton = user("Anton", UserRole.USER)
        user("Bo", UserRole.USER)

        users.updateBackerBadge(ana.id!!, "Kickstarter Backer", "rocket")
        users.updateBackerBadge(anton.id!!, "Early Bird", "bird")
        em.clear()

        assertThat(service.findBackers("").map { it.nickname }).containsExactly("Ana", "Anton")
        assertThat(service.findBackers("ant").map { it.nickname }).containsExactly("Anton")
        assertThat(users.findById(anton.id!!).get().backerBadgeIcon).isEqualTo("bird")

        users.updateBackerBadge(ana.id!!, null, null)
        em.clear()

        assertThat(service.findBackers("").map { it.nickname }).containsExactly("Anton")
    }

    @Test
    fun `the lookup treats percent and underscore as plain characters`() {
        user("a_b", UserRole.USER)
        user("axb", UserRole.USER)

        assertThat(service.find("a_").map { it.nickname }).containsExactly("a_b")
        assertThat(service.find("%").map { it.nickname }).isEmpty()
    }

    @Test
    fun `the audit trail reads newest first with both nicknames, cut to the limit`() {
        service.grant(admin.id!!, player.id!!, "MODERATOR")
        em.flush()
        Thread.sleep(5)
        service.grant(admin.id!!, player.id!!, "ADMIN")
        em.flush()

        val all = service.changes(50)

        assertThat(all.map { it.role }).containsExactly(UserRole.ADMIN, UserRole.MODERATOR)
        assertThat(all.first().actorNickname).isEqualTo("root-admin")
        assertThat(all.first().targetNickname).isEqualTo("Magnus")
        assertThat(all.first().action).isEqualTo(UserRoleChangeAction.GRANT)
        assertThat(all.first().createdAt).isPositive()
        assertThat(service.changes(1).map { it.role }).containsExactly(UserRole.ADMIN)
        assertThat(service.changes(0)).hasSize(1)
    }
}
