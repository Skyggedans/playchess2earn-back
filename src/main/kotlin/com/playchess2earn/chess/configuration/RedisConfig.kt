package com.playchess2earn.chess.configuration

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


@Configuration
@EnableCaching
@EnableRedisRepositories(
    basePackages = ["com.playchess2earn.chess.repository"],
    keyspaceNotificationsConfigParameter = "keyspaceEventsEnabled=true"
)
class RedisConfig {
    @Bean
    fun cacheManager(
        redisConnectionFactory: RedisConnectionFactory,
        @Qualifier("redisMapper") objectMapper: ObjectMapper,
    ): RedisCacheManager {
        val cacheConfiguration = RedisCacheConfiguration
            .defaultCacheConfig()
            .disableCachingNullValues()
            .serializeKeysWith(SerializationPair.fromSerializer(StringRedisSerializer()))
            .serializeValuesWith(
                SerializationPair.fromSerializer(
                    Jackson2JsonRedisSerializer(objectMapper, Any::class.java)
                )
            )

        return RedisCacheManager
            .builder(redisConnectionFactory)
            .cacheDefaults(cacheConfiguration)
            .transactionAware()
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
}
