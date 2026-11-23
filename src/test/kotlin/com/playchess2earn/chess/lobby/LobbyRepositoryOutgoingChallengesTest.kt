package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.util.Date

/**
 * The rows behind `GET /lobby/challenges/outgoing` (EG-800): the challenges a
 * player sent that are still waiting for an answer, newest first.
 */
class LobbyRepositoryOutgoingChallengesTest : PostgresRepositoryTest() {
    @Autowired private lateinit var lobby: LobbyRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var alice: User

    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        alice = users.save(User(email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER)))
    }

    @Test
    fun `only the sender's own waiting challenges are listed, newest first`() {
        game("older", creator = alice, to = "bob", minutesAgo = 5)
        game("newer", creator = alice, to = "carol", minutesAgo = 1)
        game("answered", creator = alice, to = "dave", status = LobbyGameStatus.ACCEPTED)
        game("withdrawn", creator = alice, to = "erin", status = LobbyGameStatus.CANCELED)
        game("public", creator = alice, to = null, type = GameType.PUBLIC)
        game("received", creator = bob, to = "alice")

        val ids =
            lobby
                .findByCreatorNicknameAndTypeAndStatusOrderByCreatedAtDesc(
                    "alice",
                    GameType.CHALLENGE,
                    LobbyGameStatus.WAIT,
                ).map { it.id }

        assertThat(ids).containsExactly("newer", "older")
    }

    private fun game(
        id: String,
        creator: User,
        to: String?,
        minutesAgo: Int = 0,
        type: GameType = GameType.CHALLENGE,
        status: LobbyGameStatus = LobbyGameStatus.WAIT,
    ) {
        val game =
            LobbyGame(
                id = id,
                bet = BigDecimal.ZERO,
                time = 180_000,
                timeIncrement = 0,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = creator.nickname,
                nicknameToChallenge = to,
                type = type,
                creator = creator,
                status = status,
            )

        entityManager.persist(game)
        entityManager.flush()

        // `@CreationTimestamp` fills the column on insert, so the age the
        // ordering depends on has to be written afterwards.
        entityManager
            .createNativeQuery("UPDATE lobby SET created_at = :stamp WHERE id = :id")
            .setParameter("stamp", Date(System.currentTimeMillis() - minutesAgo * 60_000L))
            .setParameter("id", id)
            .executeUpdate()

        entityManager.clear()
    }
}
