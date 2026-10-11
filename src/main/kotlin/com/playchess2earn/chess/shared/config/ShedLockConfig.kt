package com.playchess2earn.chess.shared.config

import net.javacrumbs.shedlock.core.LockProvider
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.connection.RedisConnectionFactory

/**
 * Enables ShedLock so node-wide @Scheduled tasks annotated with @SchedulerLock run
 * once per tick across the whole cluster instead of once per replica (e.g. the
 * live-games broadcast). Backed by the existing Redis via Spring Data's
 * RedisConnectionFactory; lock keys live under the "pc2e-shedlock" prefix.
 *
 * The lock alone only stops two runs overlapping. Once a period across the
 * cluster takes a window held for nearly the whole period, which [LockWindows]
 * works out from the job's own period (EG-530).
 *
 * defaultLockAtMostFor is the safety net for tasks that don't set their own: if a
 * node dies while holding a lock, it auto-expires after this so the job isn't
 * blocked forever. The game-timeout scan (GameSchedule) is intentionally NOT
 * locked — it must run on every node and is made idempotent by a per-game Redis claim.
 * Nor is the GeoIP reload: each node holds its own reader and must reload it (EG-522).
 */
@Configuration
@EnableSchedulerLock(defaultLockAtMostFor = "PT30S")
class ShedLockConfig {
    @Bean
    fun lockProvider(connectionFactory: RedisConnectionFactory): LockProvider =
        RedisLockProvider(connectionFactory, "pc2e-shedlock")

    /** Named: the annotations call it from SpEL as `@lockWindows`. */
    @Bean
    fun lockWindows() = LockWindows()
}
