package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.dto.ProfileActivityDayDto
import com.playchess2earn.chess.lobby.LobbyGame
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
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * The per-day strip under the profile's rating chart (EG-812), run against
 * Postgres because the day is cut in SQL: a bucket that resolved in the
 * session's zone instead of UTC would only show up when the query runs.
 */
class ProfileActivityServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var repository: ProfileActivityRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var service: ProfileActivityService
    private lateinit var zoe: User
    private lateinit var rook: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe"))
        rook = users.save(user("rook_lift"))
        service =
            ProfileActivityService(
                profileActivityRepository = repository,
                clock = Clock.fixed(Instant.parse("2026-11-24T10:00:00Z"), ZoneOffset.UTC),
            )
    }

    @Test
    fun `a day's rounds are split into staked, rated and casual`() {
        board("s1", bet = BigDecimal.TEN, at = "2026-11-20T09:00:00Z")
        board("s2", bet = BigDecimal.ONE, at = "2026-11-20T10:00:00Z")
        board("t1", type = GameType.TOURNAMENT, at = "2026-11-20T11:00:00Z")
        board("c1", at = "2026-11-20T12:00:00Z")
        board("c2", type = GameType.CHALLENGE, at = "2026-11-20T13:00:00Z")
        board("c3", at = "2026-11-20T14:00:00Z")

        assertThat(service.daily(zoe.id!!, days = 30, variant = null, speed = null))
            .containsExactly(ProfileActivityDayDto(date = "2026-11-20", staked = 2, rated = 1, casual = 3))
    }

    @Test
    fun `days are cut at UTC midnight and come back oldest first with empty days left out`() {
        board("late", at = "2026-11-21T23:30:00Z")
        board("early", at = "2026-11-22T00:30:00Z")
        board("later", bet = BigDecimal.TEN, at = "2026-11-24T08:00:00Z")

        assertThat(service.daily(zoe.id!!, days = 30, variant = null, speed = null))
            .containsExactly(
                ProfileActivityDayDto(date = "2026-11-21", staked = 0, rated = 0, casual = 1),
                ProfileActivityDayDto(date = "2026-11-22", staked = 0, rated = 0, casual = 1),
                ProfileActivityDayDto(date = "2026-11-24", staked = 1, rated = 0, casual = 0),
            )
    }

    @Test
    fun `the window is the last N UTC days, today included`() {
        board("before", at = "2026-11-17T23:59:00Z")
        board("first", at = "2026-11-18T00:01:00Z")

        assertThat(service.daily(zoe.id!!, days = 7, variant = null, speed = null).map { it.date })
            .containsExactly("2026-11-18")
    }

    @Test
    fun `a category narrows the strip to the chart's variant and speed`() {
        board("blitz", at = "2026-11-20T09:00:00Z")
        board("rapid", timeBase = 600_000, at = "2026-11-20T10:00:00Z")
        board("zh", variant = GameVariant.CRAZY_HOUSE, at = "2026-11-20T11:00:00Z")

        assertThat(service.daily(zoe.id!!, days = 30, variant = GameVariant.CLASSIC, speed = Speed.BLITZ))
            .containsExactly(ProfileActivityDayDto(date = "2026-11-20", staked = 0, rated = 0, casual = 1))
    }

    @Test
    fun `a variant alone counts every clock it was played on`() {
        board("zh-blitz", variant = GameVariant.CRAZY_HOUSE, at = "2026-11-20T09:00:00Z")
        board("zh-rapid", variant = GameVariant.CRAZY_HOUSE, timeBase = 600_000, at = "2026-11-20T10:00:00Z")
        board("classic", at = "2026-11-20T11:00:00Z")

        assertThat(service.daily(zoe.id!!, days = 30, variant = GameVariant.CRAZY_HOUSE, speed = null))
            .containsExactly(ProfileActivityDayDto(date = "2026-11-20", staked = 0, rated = 0, casual = 2))
    }

    @Test
    fun `only the player's own finished rounds count`() {
        val other = users.save(user("bystander"))

        board("theirs", white = rook, black = other, at = "2026-11-20T09:00:00Z")
        board("live", status = GameStatus.PROGRESS, winner = null, at = "2026-11-20T10:00:00Z")
        board("mine", white = rook, black = zoe, at = "2026-11-20T11:00:00Z")

        assertThat(service.daily(zoe.id!!, days = 30, variant = null, speed = null))
            .containsExactly(ProfileActivityDayDto(date = "2026-11-20", staked = 0, rated = 0, casual = 1))
    }

    @Test
    fun `the period is clamped to a year so the endpoint cannot be asked for all time`() {
        board("old", at = "2025-11-01T12:00:00Z")
        board("year", at = "2025-11-25T12:00:00Z")

        assertThat(service.daily(zoe.id!!, days = 10_000, variant = null, speed = null).map { it.date })
            .containsExactly("2025-11-25")
        assertThat(service.daily(zoe.id!!, days = 0, variant = null, speed = null)).isEmpty()
    }

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    @Suppress("LongParameterList")
    private fun board(
        gameId: String,
        white: User = zoe,
        black: User = rook,
        winner: GameSide? = GameSide.WHITE,
        status: GameStatus = GameStatus.RESIGN,
        bet: BigDecimal = BigDecimal.ZERO,
        type: GameType = GameType.PUBLIC,
        variant: GameVariant = GameVariant.CLASSIC,
        timeBase: Int = 180_000,
        at: String,
    ) {
        val endedAt = Date.from(Instant.parse(at))
        val lobby =
            LobbyGame(
                id = gameId,
                bet = bet,
                time = timeBase,
                timeIncrement = 2_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = variant,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = white.nickname,
                type = type,
                creator = white,
            )

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                winnerSide = winner,
            ),
        )
        entityManager.flush()
        entityManager.mirrorRound(gameId, endedAt = endedAt)
        entityManager.clear()
    }
}
