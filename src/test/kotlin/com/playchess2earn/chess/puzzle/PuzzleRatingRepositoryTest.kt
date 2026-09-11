package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The batch rating lookup behind the hub's live strip.
 *
 * A projection over `puzzle_ratings` keyed by user, run against Postgres so the
 * aliases the interface reads by are proven to survive the engine — the query
 * is one `IN` list, and the strip dereferences every row it gets back.
 */
class PuzzleRatingRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var ratings: PuzzleRatingRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Test
    fun `only the asked users come back, each with their own rating`() {
        val ann = users.save(user("ann"))
        val bob = users.save(user("bob"))
        val cid = users.save(user("cid"))

        ratings.save(PuzzleRating(user = ann, rating = 1712.4))
        ratings.save(PuzzleRating(user = bob, rating = 1388.9))
        ratings.save(PuzzleRating(user = cid, rating = 2001.0))

        entityManager.flush()
        entityManager.clear()

        val rows = ratings.findRatingsByUserIdIn(listOf(ann.id!!, bob.id!!))

        assertThat(rows.map { it.userId to it.rating })
            .containsExactlyInAnyOrder(ann.id!! to 1712.4, bob.id!! to 1388.9)
    }

    @Test
    fun `a user without a ladder yields no row rather than a null one`() {
        val ann = users.save(user("ann"))

        entityManager.flush()
        entityManager.clear()

        assertThat(ratings.findRatingsByUserIdIn(listOf(ann.id!!))).isEmpty()
    }

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )
}
