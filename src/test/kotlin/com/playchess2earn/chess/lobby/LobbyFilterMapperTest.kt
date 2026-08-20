package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.dto.UserDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.Date

/**
 * `mapToFilter` decides which cached subscriber filters a game belongs to, and
 * used to be generated. MapStruct emitted `new LobbyFilterDto()` and nothing
 * else — `LobbyFilterDto` is a Kotlin data class whose params all default, so
 * Kotlin adds a no-arg constructor, MapStruct picks it, and immutable `val`
 * properties leave it nothing to assign.
 *
 * It failed silently and in three places at once: the row rank was computed
 * over an unfiltered population, the boost tiers had no #1 or #3 to price
 * against, and `combineFilters` intersected every subscriber filter down to
 * empty, so filtered topics broadcast nothing.
 */
class LobbyFilterMapperTest {
    private val mapper = LobbyMapperImpl(UserMapperImpl())

    private val game =
        LobbyGameDto(
            id = "g1",
            creator =
                UserDto(
                    id = 7L,
                    email = "creator@example.com",
                    nickname = "creator",
                    roles = listOf(UserRole.USER),
                ),
            bet = BigDecimal("10"),
            time = 180000,
            timeIncrement = 2000,
            timeLimit = GameTimeLimit.LIMITED,
            ratingRangeMin = -750,
            ratingRangeMax = 750,
            variant = GameVariant.CRAZY_HOUSE,
            recordable = true,
            side = GameSideSelection.RANDOM,
            status = LobbyGameStatus.WAIT,
            whitePlayer = null,
            blackPlayer = null,
            whitePlayerOnline = false,
            blackPlayerOnline = false,
            creatorOnline = true,
            creatorNickname = "creator",
            commission = BigDecimal.ZERO,
            type = GameType.PUBLIC,
            createdAt = Date(),
        )

    @Test
    fun `a game's filter carries the fields a subscriber can filter on`() {
        val filter = mapper.mapToFilter(game)

        assertThat(filter.bet).isEqualByComparingTo(BigDecimal("10"))
        assertThat(filter.time).isEqualTo(180000)
        assertThat(filter.timeIncrement).isEqualTo(2000)
        assertThat(filter.status).isEqualTo(LobbyGameStatus.WAIT)
        assertThat(filter.variant).isEqualTo(GameVariant.CRAZY_HOUSE)
        assertThat(filter.recordable).isTrue()
    }

    @Test
    fun `it is not the empty filter that matched nothing`() {
        val filter = mapper.mapToFilter(game)

        // The whole failure was an all-null DTO that looked like a valid answer.
        assertThat(filter).isNotEqualTo(com.playchess2earn.chess.lobby.dto.LobbyFilterDto())
    }

    @Test
    fun `nickname stays unset — a game has two players and the filter names one`() {
        assertThat(mapper.mapToFilter(game).nickname).isNull()
    }
}
