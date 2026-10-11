package com.playchess2earn.chess

import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.config.RedisConfig
import com.playchess2earn.chess.shared.config.RedissonConfig
import org.junit.jupiter.api.BeforeEach
import org.redisson.Redisson
import org.redisson.api.RedissonClient
import org.redisson.config.Config
import org.springframework.data.redis.cache.RedisCacheManager
import org.springframework.data.redis.connection.RedisConnection
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.connection.RedisStandaloneConfiguration
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.StringRedisTemplate
import org.testcontainers.containers.GenericContainer
import java.util.concurrent.atomic.AtomicInteger

/**
 * Base class for tests that need a real Redis.
 *
 * A Lua script can only be tested where it runs: no fake executes one, and
 * the atomicity it exists for is invisible to a mock. The template is built
 * exactly as [RedisConfig] builds the application's, with the same mapper and
 * serializers, so a test sees the bytes production writes.
 *
 * No Spring context: the container is a singleton started once per JVM, as
 * [PostgresRepositoryTest]'s is, and every test starts from an empty database.
 * The image name carries no registry: CI pulls through
 * `TESTCONTAINERS_HUB_IMAGE_NAME_PREFIX`.
 */
abstract class RedisTest {
    @BeforeEach
    fun flushRedis() {
        redisTemplate.execute { it.serverCommands().flushDb() }
    }

    companion object {
        private val redis: GenericContainer<*> =
            GenericContainer("redis:8-alpine")
                .withExposedPorts(6379)
                .apply { start() }

        private val connectionFactory: LettuceConnectionFactory by lazy {
            LettuceConnectionFactory(RedisStandaloneConfiguration(redis.host, redis.getMappedPort(6379))).apply {
                afterPropertiesSet()
                start()
            }
        }

        /** The application's template, against the test container. */
        val redisTemplate: RedisTemplate<String, Any> by lazy {
            RedisConfig().redisTemplate(connectionFactory, JacksonMapper().redisMapper()).apply { afterPropertiesSet() }
        }

        /**
         * A plain-string template against the test container, as Spring Boot
         * builds the application's `StringRedisTemplate`.
         */
        val stringRedisTemplate: StringRedisTemplate by lazy { StringRedisTemplate(connectionFactory) }

        /**
         * The application's cache manager, against the test container:
         * transaction-aware, so a write inside a transaction lands at its
         * commit, as in production.
         */
        val cacheManager: RedisCacheManager by lazy {
            RedisConfig().cacheManager(connectionFactory, JacksonMapper().redisMapper()).apply { afterPropertiesSet() }
        }

        /** A Redisson client against the test container, as [RedissonConfig] builds the application's. */
        val redisson: RedissonClient by lazy {
            Redisson.create(Config().apply { useSingleServer().address = "redis://${redis.host}:${redis.getMappedPort(6379)}" })
        }

        /**
         * The application's template, counting its round trips to Redis in
         * [roundTrips]: the template takes one connection per command, or
         * one for a whole pipeline.
         */
        fun countingTemplate(roundTrips: AtomicInteger): RedisTemplate<String, Any> =
            RedisConfig()
                .redisTemplate(CountingConnections(connectionFactory, roundTrips), JacksonMapper().redisMapper())
                .apply { afterPropertiesSet() }
    }

    private class CountingConnections(
        private val delegate: RedisConnectionFactory,
        private val taken: AtomicInteger,
    ) : RedisConnectionFactory by delegate {
        override fun getConnection(): RedisConnection {
            taken.incrementAndGet()

            return delegate.connection
        }
    }
}
