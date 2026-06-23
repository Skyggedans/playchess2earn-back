package com.playchess2earn.chess.shared.config

import org.redisson.Redisson
import org.redisson.api.RedissonClient
import org.redisson.config.Config
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration


/**
 * A standalone RedissonClient used only for distributed locks (RLock). It points
 * at the same Redis as the rest of the app but is wired by hand from the redis
 * properties, deliberately NOT via redisson-spring-boot-starter — that starter
 * would replace Spring's RedisConnectionFactory with Redisson's, changing how
 * the existing caches/RedisTemplate serialize. Keeping it separate adds locking
 * without touching cache behaviour.
 */
@Configuration
class RedissonConfig {
    @Bean(destroyMethod = "shutdown")
    fun redissonClient(
        @Value("\${spring.data.redis.host:localhost}") host: String,
        @Value("\${spring.data.redis.port:6379}") port: Int,
        @Value("\${spring.data.redis.password:}") password: String,
    ): RedissonClient {
        val config = Config()
        val server = config.useSingleServer().setAddress("redis://$host:$port")

        if (password.isNotBlank()) {
            server.setPassword(password)
        }

        return Redisson.create(config)
    }
}
