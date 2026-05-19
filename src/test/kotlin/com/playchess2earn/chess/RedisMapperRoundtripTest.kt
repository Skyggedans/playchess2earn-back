package com.playchess2earn.chess

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer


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
        val dto = StompGameDto(
            id = "abc",
            fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            currentSide = GameSide.WHITE,
            status = GameStatus.START,
            timeLimit = GameTimeLimit.LIMITED,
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
        val dtos = listOf(
            StompGameDto(id = "a", timeLimit = GameTimeLimit.LIMITED),
            StompGameDto(id = "b", timeLimit = GameTimeLimit.UNLIMITED),
        )

        val (json, read) = roundtrip(dtos)

        assertThat(json).contains("\"@type\":\"StompGameDto\"")
        assertThat(json).doesNotContain("com.playchess2earn.chess.game.dto.StompGameDto")
        assertThat(read).isEqualTo(dtos)
    }

    @Test
    fun nestedLichessCacheEntryIsRegistered() {
        val entry = GameService.LichessCacheEntry(
            variant = "standard",
            sans = listOf("e4", "e5"),
        )

        val (json, read) = roundtrip(entry)

        assertThat(json).contains("\"@type\":\"LichessCacheEntry\"")
        assertThat(read).isEqualTo(entry)
    }
}
