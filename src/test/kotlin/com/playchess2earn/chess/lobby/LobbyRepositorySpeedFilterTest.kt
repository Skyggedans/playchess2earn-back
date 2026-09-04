package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal

/**
 * The lobby's Bullet / Blitz / Rapid chips, answered by the server.
 *
 * Speed has no column: it is `time + 40 * timeIncrement` bucketed, so the chips
 * used to filter the sixteen rows of the current page while the header said "45
 * games waiting". The predicate has to agree with [SpeedClassifier] exactly, or
 * a game shows under one chip and is counted under another — which is why this
 * runs against the engine rather than a mock.
 */
class LobbyRepositorySpeedFilterTest : PostgresRepositoryTest() {
    @Autowired private lateinit var lobby: LobbyRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(
            User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)),
        )
    }

    @Test
    fun `a bullet game answers the bullet chip and no other`() {
        game("bullet", baseMinutes = 1, incrementSeconds = 0)

        assertThat(idsFor(Speed.BULLET)).containsExactly("bullet")
        assertThat(idsFor(Speed.BLITZ)).isEmpty()
    }

    @Test
    fun `the increment counts towards the bucket, not just the base`() {
        // 3+2 estimates 3*60 + 40*2 = 260s, which is blitz. Reading the base
        // alone would have called it bullet.
        game("blitz", baseMinutes = 3, incrementSeconds = 2)

        assertThat(idsFor(Speed.BLITZ)).containsExactly("blitz")
        assertThat(idsFor(Speed.BULLET)).isEmpty()
    }

    @Test
    fun `the boundary belongs to the slower bucket`() {
        // 3+0 is exactly 180s — the floor of blitz, not the ceiling of bullet.
        game("boundary", baseMinutes = 3, incrementSeconds = 0)

        assertThat(idsFor(Speed.BLITZ)).containsExactly("boundary")
        assertThat(idsFor(Speed.BULLET)).isEmpty()
    }

    @Test
    fun `a long game is rapid, and a longer one classical`() {
        game("rapid", baseMinutes = 15, incrementSeconds = 10)
        game("classical", baseMinutes = 30, incrementSeconds = 0)

        assertThat(idsFor(Speed.RAPID)).containsExactly("rapid")
        assertThat(idsFor(Speed.CLASSICAL)).containsExactly("classical")
    }

    @Test
    fun `an unlimited game is correspondence and nothing else`() {
        game("forever", baseMinutes = 0, incrementSeconds = 0, timeLimit = GameTimeLimit.UNLIMITED)

        assertThat(idsFor(Speed.CORRESPONDENCE)).containsExactly("forever")
        assertThat(idsFor(Speed.BULLET)).isEmpty()
    }

    @Test
    fun `a limited game never answers the correspondence chip`() {
        game("bullet", baseMinutes = 1, incrementSeconds = 0)

        assertThat(idsFor(Speed.CORRESPONDENCE)).isEmpty()
    }

    @Test
    fun `no chip means every game, across the buckets`() {
        game("bullet", baseMinutes = 1, incrementSeconds = 0)
        game("rapid", baseMinutes = 15, incrementSeconds = 10)

        assertThat(idsFor(null)).containsExactlyInAnyOrder("bullet", "rapid")
    }

    // ---------------------------------------------------------------- fixtures

    private fun idsFor(speed: Speed?): List<String> =
        lobby
            .filter(
                PageRequest.of(0, 20),
                LobbyFilterDto(status = LobbyGameStatus.WAIT, speed = speed),
            ).content
            .map { it.id }

    private fun game(
        id: String,
        baseMinutes: Int,
        incrementSeconds: Int,
        timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
    ) {
        entityManager.persist(
            LobbyGame(
                id = id,
                bet = BigDecimal.TEN,
                // Milliseconds on the wire and in the column, which is what makes
                // the query's arithmetic land on the classifier's thresholds.
                time = baseMinutes * 60_000,
                timeIncrement = incrementSeconds * 1_000,
                timeLimit = timeLimit,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
                status = LobbyGameStatus.WAIT,
            ),
        )

        entityManager.flush()
    }
}
