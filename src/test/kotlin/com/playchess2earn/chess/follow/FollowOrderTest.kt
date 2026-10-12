package com.playchess2earn.chess.follow

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.sql.DataSource

/**
 * "Most recently followed first" is by when the follow happened, not by id
 * (EG-513): with two replicas, each handing out ids from a block of its own,
 * the later follow can carry the lower id.
 */
class FollowOrderTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var follows: FollowRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var dataSource: DataSource

    @Test
    fun `the player followed last comes first, though that follow holds the lower id`() {
        val jdbc = JdbcTemplate(dataSource)
        val follower = user("follower")
        val lately = user("lately")
        val longAgo = user("longago")
        val now = Instant.now()

        val recent = follows.save(Follow(follower = follower, followee = lately))
        val old = follows.save(Follow(follower = follower, followee = longAgo))
        entityManager.flush()
        jdbc.update("update follows set created_at = ? where id = ?", Timestamp.from(now), recent.id)
        jdbc.update("update follows set created_at = ? where id = ?", Timestamp.from(now.minus(40, ChronoUnit.DAYS)), old.id)
        entityManager.clear()

        assertThat(follows.findFollowees(follower.id!!).map { it.id }).containsExactly(lately.id, longAgo.id)
    }

    private fun user(name: String): User =
        users.save(User(email = "follow-order-$name@example.com", nickname = "followorder$name", roles = listOf(UserRole.USER)))
}
