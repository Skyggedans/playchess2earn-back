package com.playchess2earn.chess.shared.config

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.cache.annotation.EnableCaching
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.cache.RedisCacheConfiguration
import org.springframework.data.redis.cache.RedisCacheManager
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.repository.configuration.EnableRedisRepositories
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair
import org.springframework.data.redis.serializer.StringRedisSerializer
import java.time.Duration

@Configuration
@EnableCaching
@EnableRedisRepositories(
    basePackages = ["com.playchess2earn.chess.repository"],
    keyspaceNotificationsConfigParameter = "keyspaceEventsEnabled=true",
)
class RedisConfig {
    @Bean
    fun cacheManager(
        redisConnectionFactory: RedisConnectionFactory,
        @Qualifier("redisMapper") objectMapper: ObjectMapper,
    ): RedisCacheManager {
        val cacheConfiguration =
            RedisCacheConfiguration
                .defaultCacheConfig()
                .disableCachingNullValues()
                .serializeKeysWith(SerializationPair.fromSerializer(StringRedisSerializer()))
                .serializeValuesWith(
                    SerializationPair.fromSerializer(
                        Jackson2JsonRedisSerializer(objectMapper, Any::class.java),
                    ),
                )

        // Per-cache TTLs. The default config has none, which is right for caches
        // that are invalidated explicitly — but a cache with neither a TTL nor a
        // @CacheEvict never changes again, so anything read-through must say how
        // stale it is allowed to get.
        return RedisCacheManager
            .builder(redisConnectionFactory)
            .cacheDefaults(cacheConfiguration)
            .withInitialCacheConfigurations(
                mapOf(
                    // A rolling 7-day money board. Five minutes late is
                    // invisible; frozen forever is a bug report.
                    CACHE_PUZZLE_LEADERBOARD to cacheConfiguration.entryTtl(Duration.ofMinutes(5)),
                    // Which puzzle modes wear the 🔥 badge, from a week of
                    // seated players. The same board's clock: five minutes late
                    // is invisible.
                    CACHE_PUZZLE_POPULAR to cacheConfiguration.entryTtl(Duration.ofMinutes(5)),
                    // The Watch hub's rail. Short, because the pool rows carry
                    // LIVE badges: a five-minute-old "live now" is not stale,
                    // it is wrong.
                    CACHE_WATCH_HIGHLIGHTS to cacheConfiguration.entryTtl(Duration.ofSeconds(60)),
                    // The players catalog's weekly money rail. A week board with
                    // no live badge on it: five minutes late is invisible.
                    CACHE_PLAYERS_TOP_EARNERS to cacheConfiguration.entryTtl(Duration.ofMinutes(5)),
                    // One easy position for the landing page. Rotating it hourly
                    // keeps a returning visitor from meeting the same puzzle.
                    CACHE_PUZZLE_DEMO to cacheConfiguration.entryTtl(Duration.ofHours(1)),
                ),
            ).transactionAware()
            .build()
    }

    @Bean
    fun redisTemplate(
        redisConnectionFactory: RedisConnectionFactory,
        @Qualifier("redisMapper") objectMapper: ObjectMapper,
    ): RedisTemplate<String, Any> {
        val redisTemplate = RedisTemplate<String, Any>()
        val stringSerializer = StringRedisSerializer()
        val genericSerializer =
            Jackson2JsonRedisSerializer(objectMapper, Any::class.java)

        with(redisTemplate) {
            connectionFactory = redisConnectionFactory
            hashKeySerializer = stringSerializer
            hashValueSerializer = genericSerializer
            keySerializer = stringSerializer
            valueSerializer = genericSerializer
        }

        return redisTemplate
    }

    companion object {
        /**
         * Cache names owned by the puzzle module. Declared here because this is
         * where their TTLs live; the module refers to the same strings.
         */
        const val CACHE_PUZZLE_LEADERBOARD = "puzzle_leaderboard_cache"
        const val CACHE_PUZZLE_POPULAR = "puzzle_popular_cache"
        const val CACHE_PUZZLE_DEMO = "puzzle_demo_cache"

        /** The Watch hub's side rail, owned by the `game` module. */
        const val CACHE_WATCH_HIGHLIGHTS = "watch_highlights_cache"
        const val CACHE_PLAYERS_TOP_EARNERS = "players_top_earners_cache"
    }
}
