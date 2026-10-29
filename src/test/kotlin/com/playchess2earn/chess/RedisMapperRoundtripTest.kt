package com.playchess2earn.chess

import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.WatchEarnerRowDto
import com.playchess2earn.chess.game.dto.WatchHighlightsDto
import com.playchess2earn.chess.game.dto.WatchPoolRowDto
import com.playchess2earn.chess.lobby.MatchmakingCriteria
import com.playchess2earn.chess.lobby.MatchmakingPairing
import com.playchess2earn.chess.lobby.MatchmakingSeek
import com.playchess2earn.chess.player.PlayerPresence
import com.playchess2earn.chess.player.dto.PlayerEarnerRowDto
import com.playchess2earn.chess.player.dto.PlayerPresenceRowDto
import com.playchess2earn.chess.player.dto.PlayersPresenceDto
import com.playchess2earn.chess.player.dto.PlayersTopEarnersDto
import com.playchess2earn.chess.puzzle.PuzzleMode
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer
import java.math.BigDecimal

/**
 * Locks in the Redis serializer contract: cached values are written by
 * Jackson with a logical "@type" label, not by FQN. If a class moves
 * package, existing cache entries remain readable.
 *
 * The serializer is constructed the same way as in production
 * (`RedisConfig.cacheManager`) so this test exercises the actual write
 * path Spring uses for cache values.
 */
class RedisMapperRoundtripTest {
    private val serializer = Jackson2JsonRedisSerializer(JacksonMapper().redisMapper(), Any::class.java)

    private fun roundtrip(value: Any): Pair<String, Any> {
        val bytes = serializer.serialize(value)
        val json = String(bytes)
        val read = serializer.deserialize(bytes)!!

        return json to read
    }

    @Test
    fun stompGameDtoCarriesLogicalTypeName() {
        val dto =
            StompGameDto(
                id = "abc",
                fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
                currentSide = GameSide.WHITE,
                status = GameStatus.START,
                timeLimit = GameTimeLimit.LIMITED,
                concludedBy = "alice",
                conclusionReason = com.playchess2earn.chess.game.GameConclusionReason.RESIGNATION,
            )

        val (json, read) = roundtrip(dto)

        // The DTO itself uses a logical name; enum fields fall back to FQN
        // (acceptable — they're stable JDK/project enums, not user code that
        // gets renamed). The important invariant is that `StompGameDto`'s
        // package path is *not* baked in.
        assertThat(json).contains("\"@type\":\"StompGameDto\"")
        assertThat(json).doesNotContain("com.playchess2earn.chess.game.dto.StompGameDto")
        assertThat(read).isEqualTo(dto)
    }

    @Test
    fun listOfStompGameDtoCarriesLogicalTypeNames() {
        val dtos =
            listOf(
                StompGameDto(id = "a", timeLimit = GameTimeLimit.LIMITED),
                StompGameDto(id = "b", timeLimit = GameTimeLimit.UNLIMITED),
            )

        val (json, read) = roundtrip(dtos)

        assertThat(json).contains("\"@type\":\"StompGameDto\"")
        assertThat(json).doesNotContain("com.playchess2earn.chess.game.dto.StompGameDto")
        assertThat(read).isEqualTo(dtos)
    }

    /**
     * Matchmaking keeps its whole in-flight state in Redis, so anything it
     * stores has to survive a round trip — and a derived property is exactly
     * what breaks that. Jackson serialises getters, so a computed `val` is
     * written out and then rejected on read as an unknown field, which surfaces
     * as a 500 on the *second* search rather than the first.
     */
    @Test
    fun aSeekSurvivesTheRoundTripDespiteItsDerivedPoolKey() {
        val seek =
            MatchmakingSeek(
                id = "s1",
                userId = 7,
                rating = 1486,
                criteria =
                    MatchmakingCriteria(
                        variant = GameVariant.CLASSIC,
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 600_000,
                        timeIncrement = 1_000,
                        bet = BigDecimal.TEN,
                        recordable = false,
                    ),
                queuedAtEpochMs = 1735689600000,
            )

        val (json, read) = roundtrip(seek)

        assertThat(json).doesNotContain("\"pool\"")
        assertThat(read).isEqualTo(seek)
    }

    @Test
    fun aPairingSurvivesTheRoundTripDespiteItsDerivedAcceptanceFlag() {
        val seek = { id: String, userId: Long ->
            MatchmakingSeek(
                id = id,
                userId = userId,
                rating = 1500,
                criteria =
                    MatchmakingCriteria(
                        variant = GameVariant.CLASSIC,
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 600_000,
                        timeIncrement = 1_000,
                        bet = BigDecimal.TEN,
                        recordable = false,
                    ),
                queuedAtEpochMs = 1735689600000,
            )
        }

        val pairing =
            MatchmakingPairing(
                id = "p1",
                white = seek("s1", 1),
                black = seek("s2", 2),
                expiresAtEpochMs = 1735689608000,
                whiteAccepted = true,
            )

        val (json, read) = roundtrip(pairing)

        assertThat(json).doesNotContain("\"bothAccepted\"")
        assertThat(read).isEqualTo(pairing)
    }

    /** A Full search's declaration rides on its seek into the seat it ends in (EG-639). */
    @Test
    fun `a seek that declared its screen comes back with it`() {
        val seek = fullSeek(screenCapable = true)

        val (_, read) = roundtrip(seek)

        assertThat(read).isEqualTo(seek)
        assertThat((read as MatchmakingSeek).criteria.screenCapable).isTrue()
    }

    /**
     * The redis mapper fails on unknown properties, so a seek the old client
     * causes must carry no new field: a replica still on the previous build
     * reads it during the rolling deploy.
     */
    @Test
    fun `a seek that declared nothing writes no screenCapable`() {
        val seek = fullSeek(screenCapable = null)

        val (json, read) = roundtrip(seek)

        assertThat(json).doesNotContain("screenCapable")
        assertThat(read).isEqualTo(seek)
    }

    @Test
    fun nestedLichessCacheEntryIsRegistered() {
        val entry =
            GameService.LichessCacheEntry(
                variant = "standard",
                sans = listOf("e4", "e5"),
            )

        val (json, read) = roundtrip(entry)

        assertThat(json).contains("\"@type\":\"LichessCacheEntry\"")
        assertThat(read).isEqualTo(entry)
    }

    @Test
    fun watchHighlightsCarryLogicalTypeNames() {
        val dto =
            WatchHighlightsDto(
                topPools =
                    listOf(
                        WatchPoolRowDto(
                            rank = 1,
                            gameId = "g1",
                            whiteNickname = "kingslayer_x",
                            blackNickname = "angryswan732",
                            variant = GameVariant.CLASSIC,
                            pool = BigDecimal("2140.00"),
                            live = true,
                        ),
                    ),
                topEarners =
                    listOf(
                        WatchEarnerRowDto(
                            rank = 1,
                            userId = 7,
                            nickname = "zugzwang_zoe",
                            avatarUrl = null,
                            games = 14,
                            wins = 11,
                            profit = BigDecimal("412.00"),
                        ),
                    ),
            )

        val (json, read) = roundtrip(dto)

        assertThat(json).contains("\"@type\":\"WatchHighlightsDto\"")
        assertThat(json).contains("\"@type\":\"WatchPoolRowDto\"")
        assertThat(json).contains("\"@type\":\"WatchEarnerRowDto\"")
        assertThat(json).doesNotContain("com.playchess2earn.chess.game.dto.")
        assertThat(read).isEqualTo(dto)
    }

    /** The players catalog's weekly money rail is cached whole. */
    @Test
    fun playersTopEarnersCarryLogicalTypeNames() {
        val dto =
            PlayersTopEarnersDto(
                period = "week",
                rows =
                    listOf(
                        PlayerEarnerRowDto(
                            rank = 1,
                            userId = 7,
                            nickname = "zugzwang_zoe",
                            avatarUrl = null,
                            country = "NO",
                            title = "WIM",
                            games = 14,
                            wins = 11,
                            earned = BigDecimal("412.00"),
                            delta = BigDecimal("-38.00"),
                        ),
                    ),
            )

        val (json, read) = roundtrip(dto)

        assertThat(json).contains("\"@type\":\"PlayersTopEarnersDto\"")
        assertThat(json).contains("\"@type\":\"PlayerEarnerRowDto\"")
        assertThat(json).doesNotContain("com.playchess2earn.chess.player.dto.")
        assertThat(read).isEqualTo(dto)
    }

    /**
     * The presence ticker's payload. Not itself cached, but the broadcaster
     * keeps its previous snapshot in Redis and the DTO travels the same mapper.
     */
    @Test
    fun playersPresenceCarriesLogicalTypeNames() {
        val dto =
            PlayersPresenceDto(
                changes =
                    listOf(
                        PlayerPresenceRowDto(userId = 7, presence = PlayerPresence.PLAYING, gameId = "g1"),
                        PlayerPresenceRowDto(userId = 8, presence = PlayerPresence.IDLE),
                    ),
            )

        val (json, read) = roundtrip(dto)

        assertThat(json).contains("\"@type\":\"PlayersPresenceDto\"")
        assertThat(json).contains("\"@type\":\"PlayerPresenceRowDto\"")
        assertThat(json).doesNotContain("com.playchess2earn.chess.player.dto.")
        assertThat(read).isEqualTo(dto)
    }

    /**
     * The 🔥 badge's cache is a `Set<PuzzleMode>`, and a set of enums is the
     * shape default typing is worst at: the collection class and every element
     * go out under type tags. `PuzzlePopularityCache` builds a `LinkedHashSet`
     * on purpose, so that is the class pinned here — at one element, where a
     * `setOf` would have been a `SingletonSet`, at two, and empty, which is the
     * answer the cache holds for as long as paid modes are off and a
     * `kotlin.collections.EmptySet` would not have been.
     */
    @Test
    fun aPopularModesSetOfOneSurvivesTheRoundTrip() {
        val modes: Set<PuzzleMode> = linkedSetOf(PuzzleMode.DUEL)

        val (json, read) = roundtrip(modes)

        assertThat(json).contains("DUEL")
        assertThat(read).isInstanceOf(Set::class.java)
        assertThat(read).isEqualTo(modes)
    }

    @Test
    fun aPopularModesSetOfTwoSurvivesTheRoundTripInOrder() {
        val modes: Set<PuzzleMode> = linkedSetOf(PuzzleMode.DUEL, PuzzleMode.RACE)

        val (_, read) = roundtrip(modes)

        assertThat(read).isInstanceOf(Set::class.java)
        assertThat((read as Set<*>).toList()).containsExactly(PuzzleMode.DUEL, PuzzleMode.RACE)
    }

    @Test
    fun anEmptyPopularModesSetSurvivesTheRoundTrip() {
        val modes: Set<PuzzleMode> = LinkedHashSet()

        val (json, read) = roundtrip(modes)

        assertThat(json).doesNotContain("kotlin.collections")
        assertThat(read).isInstanceOf(Set::class.java)
        assertThat(read as Set<*>).isEmpty()
    }

    private fun fullSeek(screenCapable: Boolean?) =
        MatchmakingSeek(
            id = "s1",
            userId = 7,
            rating = 1486,
            criteria =
                MatchmakingCriteria(
                    variant = GameVariant.CLASSIC,
                    timeLimit = GameTimeLimit.LIMITED,
                    time = 600_000,
                    timeIncrement = 1_000,
                    bet = BigDecimal.TEN,
                    recordable = true,
                    screenCapable = screenCapable,
                ),
            queuedAtEpochMs = 1735689600000,
        )
}
