package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.GamePgnRequest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.persistence.EntityManager
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.cache.CacheManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Who gets which games, and what the file is called.
 *
 * `PgnWriterTest` covers what a block says. This covers the two things around
 * it that a writer test cannot see: the ownership filter, which is the whole
 * authorization story for this endpoint, and the response headers, which is
 * where a mistake still compiles.
 */
class GamePgnExportTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val me = user("winged004")

    /** Mockito's matchers are declared platform-nullable; Kotlin needs telling. */
    private fun <T> nn(value: T?): T = value as T

    private fun user(nickname: String) =
        User(id = 7L, email = "me@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    private val service =
        GameService(
            cacheManager = mock(CacheManager::class.java),
            entityManager = mock(EntityManager::class.java),
            gameMapper = mock(GameMapper::class.java),
            gameMoveMapper = mock(GameMoveMapper::class.java),
            gameRepository = gameRepository,
            gamePresenceService = mock(GamePresenceService::class.java),
            gameRoundRepository = gameRoundRepository,
            lichessMapper = mock(LichessMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            lobbyMapper = mock(com.playchess2earn.chess.lobby.LobbyMapper::class.java),
            moneyService = mock(com.playchess2earn.chess.money.MoneyService::class.java),
            maintenanceState = mock(com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort::class.java),
            fairPlayRefundRepository = mock(com.playchess2earn.chess.money.FairPlayRefundRepository::class.java),
            ratingService = mock(com.playchess2earn.chess.rating.RatingService::class.java),
            redisTemplate = redisTemplate,
            runningGamesService = mock(RunningGamesService::class.java),
            userService = mock(UserService::class.java),
            lobbyService = mock(com.playchess2earn.chess.lobby.LobbyService::class.java),
            self = mock(GameService::class.java),
            lobbyRepository = mock(com.playchess2earn.chess.lobby.LobbyRepository::class.java),
            reputationPort = mock(ReputationPort::class.java),
            referralPort = mock(ReferralPort::class.java),
            trophyPort = mock(TrophyPort::class.java),
            tournamentPort = mock(TournamentPort::class.java),
            gameLimits = GameLimitsProperties(),
            antiCheat = AntiCheatProperties(),
        )

    private fun game(id: String): Game {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeIncrement = 0,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "winged004",
                type = GameType.PUBLIC,
                creator = me,
            )

        return Game(
            id = id,
            lobby = lobby,
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.FINISH,
            whitePlayerNickname = "winged004",
            blackPlayerNickname = "susanin",
        ).apply { createdAt = Date.from(Instant.parse("2026-06-10T18:42:00Z")) }
    }

    private fun round(
        gameId: String,
        number: Int = 1,
        sans: String? = "e4 e5",
    ) = GameRound(
        gameId = gameId,
        number = number,
        game = game(gameId),
        sans = sans,
        halfMoves = 2,
        status = GameStatus.FINISH,
        winnerSide = GameSide.WHITE,
    ).apply { endedAt = Instant.parse("2026-06-10T19:07:11Z") }

    @Test
    fun `a stranger's id is skipped rather than refused`() {
        // The repository filters by participation, so an id the caller did not
        // play in never comes back — and the export is quiet about it. A 403
        // here would answer "that game exists but is not yours", which is an
        // oracle: the list is built client-side and can legitimately go stale.
        given(gameRepository.findOwnedByIds(nn(any()), anyLong())).willReturn(listOf(game("mine")))
        given(gameRoundRepository.findAllByGameIdInOrderByGameIdAscNumberAsc(nn(any())))
            .willReturn(listOf(round("mine")))

        val pgn = service.exportPgn(me.id!!, listOf("mine", "someone-elses", "never-existed"))

        assertThat(pgn).contains("[Site \"https://playchess2earn.com/mine\"]")
        assertThat(pgn).doesNotContain("someone-elses")
    }

    @Test
    fun `the file comes back in the order the caller asked for`() {
        // They sorted the table before pressing the button; a file in database
        // order has thrown that away. The stub deliberately answers in a
        // different order from the one asked for — that is what makes this a
        // test of the service's re-sort rather than of the query's ORDER BY.
        given(gameRepository.findOwnedByIds(nn(any()), anyLong()))
            .willReturn(listOf(game("a"), game("b"), game("c")))
        given(gameRoundRepository.findAllByGameIdInOrderByGameIdAscNumberAsc(nn(any())))
            .willReturn(listOf(round("a"), round("b"), round("c")))

        val pgn = service.exportPgn(me.id!!, listOf("c", "a", "b"))

        assertThat(pgn.indexOf("/c\"")).isLessThan(pgn.indexOf("/a\""))
        assertThat(pgn.indexOf("/a\"")).isLessThan(pgn.indexOf("/b\""))
    }

    @Test
    fun `an export where nothing survives is empty, not a file of headers`() {
        given(gameRepository.findOwnedByIds(nn(any()), anyLong())).willReturn(emptyList())

        assertThat(service.exportPgn(me.id!!, listOf("nope"))).isEmpty()
    }

    @Test
    fun `a game whose rounds were all abandoned before a move exports as nothing`() {
        given(gameRepository.findOwnedByIds(nn(any()), anyLong())).willReturn(listOf(game("mine")))
        given(gameRoundRepository.findAllByGameIdInOrderByGameIdAscNumberAsc(nn(any())))
            .willReturn(listOf(round("mine", sans = null)))

        assertThat(service.exportPgn(me.id!!, listOf("mine"))).isEmpty()
    }

    @Test
    fun `more games than the cap is refused by validation`() {
        val validator = Validation.buildDefaultValidatorFactory().validator

        assertThat(validator.validate(GamePgnRequest(gameIds = List(501) { "g$it" })))
            .singleElement()
            .extracting { it.message }
            .isEqualTo("Too many games in one export")

        assertThat(validator.validate(GamePgnRequest(gameIds = List(500) { "g$it" }))).isEmpty()
        assertThat(validator.validate(GamePgnRequest(gameIds = emptyList()))).isNotEmpty()
    }

    @Test
    fun `the download is named after the caller, with the name actually interpolated`() {
        // This assertion exists because the header was once written with the
        // dollar escaped, which compiles and ships a file literally called
        // `playchess2earn-${'$'}{user.nickname}-${'$'}stamp.pgn`.
        val headers = exportHeaders(nickname = "winged004")

        assertThat(headers.getFirst(HttpHeaders.CONTENT_DISPOSITION))
            .startsWith("attachment; filename=\"playchess2earn-winged004-")
            .endsWith(".pgn\"")
    }

    @Test
    fun `a nickname cannot break out of the header`() {
        // Nicknames come from a users row, and Content-Disposition is a header:
        // a quote closes the parameter early, a newline splits the response.
        val headers = exportHeaders(nickname = "ev\"il\r\nX-Injected: 1")
        val disposition = headers.getFirst(HttpHeaders.CONTENT_DISPOSITION)!!

        // The characters are what matters, not the letters: every quote and
        // line break is gone, so what is left cannot close the parameter or
        // start a header of its own. `X-Injected` surviving as filename text is
        // the correct outcome — it is a filename, and an odd one.
        assertThat(disposition.removePrefix("attachment; filename=\"").removeSuffix("\""))
            .doesNotContain("\"", "\r", "\n")
        assertThat(disposition).startsWith("attachment; filename=\"playchess2earn-ev_il_")
    }

    @Test
    fun `a nickname with nothing usable in it still names a file`() {
        val headers = exportHeaders(nickname = "!!!")

        assertThat(headers.getFirst(HttpHeaders.CONTENT_DISPOSITION))
            .startsWith("attachment; filename=\"playchess2earn-games-")
    }

    private fun exportHeaders(nickname: String): HttpHeaders {
        val userService = mock(UserService::class.java)
        val gameService = mock(GameService::class.java)
        val authentication = mock(Authentication::class.java)

        given(userService.getAuthenticatedUser(nn(any()))).willReturn(user(nickname))
        given(gameService.exportPgn(anyLong(), nn(any()))).willReturn("")

        return GameController(gameService, mock(HeadToHeadService::class.java), userService)
            .exportPgn(authentication, GamePgnRequest(gameIds = listOf("g1")))
            .headers
    }
}
