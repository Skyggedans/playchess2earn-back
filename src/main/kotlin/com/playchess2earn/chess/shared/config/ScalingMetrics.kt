package com.playchess2earn.chess.shared.config

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.event.EventListener
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.messaging.simp.broker.BrokerAvailabilityEvent
import org.springframework.stereotype.Component
import java.util.concurrent.atomic.AtomicInteger


/**
 * Scaling-specific gauges that Boot's auto-instrumentation doesn't cover.
 * HikariCP, the JVM, HTTP, and the ThreadPoolTaskExecutor beans (asyncExecutor /
 * analysisExecutor / evaluationExecutor) are already exported automatically.
 */
@Component
class ScalingMetrics(
    registry: MeterRegistry,
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    /**
     * 1 while the STOMP message broker is available — both the in-memory
     * SimpleBroker and the external relay publish BrokerAvailabilityEvent, so this
     * is mainly a health signal for the relay (it flips to 0 if the broker TCP
     * connection drops, whereas SimpleBroker stays up with the JVM).
     */
    private val brokerAvailable = AtomicInteger(0)

    init {
        Gauge.builder("pc2e.game.timer.deadlines") {
            // Mirrors GameService.TIMER_DEADLINES — pending game-timeout deadlines
            // in the ZSET the scheduler scans. A steady climb means timeout
            // processing isn't keeping up.
            (redisTemplate.opsForZSet().size("game_timer_deadlines") ?: 0L).toDouble()
        }
            .description("Pending game-timeout deadlines in the Redis ZSET index")
            .strongReference(true)
            .register(registry)

        Gauge.builder("pc2e.stomp.broker.available") { brokerAvailable.get() }
            .description("1 when the STOMP message broker is available, else 0")
            .strongReference(true)
            .register(registry)
    }

    @EventListener
    fun onBrokerAvailability(event: BrokerAvailabilityEvent) {
        brokerAvailable.set(if (event.isBrokerAvailable) 1 else 0)
    }
}
