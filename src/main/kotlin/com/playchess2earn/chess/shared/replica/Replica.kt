package com.playchess2earn.chess.shared.replica

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** This JVM among the replicas (EG-504). Skeleton: the tests come first. */
@Component
class Replica(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val properties: ReplicaProperties,
    private val clock: Clock,
) {
    val id: String = UUID.randomUUID().toString()

    fun start() = Unit

    fun stop() = Unit

    fun refresh(): Boolean = false

    fun isAlive(replicaId: String): Boolean = false

    fun deadReplicas(): Map<String, Instant> = emptyMap()

    fun registerSession(
        sessionId: String,
        userId: Long?,
    ) = Unit

    fun sessionsOf(replicaId: String): Map<String, Long?> = emptyMap()

    fun forgetSession(
        replicaId: String,
        sessionId: String,
        onlyIfDead: Boolean,
    ): Boolean = false

    fun forgetIfEmpty(replicaId: String): Boolean = false

    fun legacyAlive(): Boolean = true

    fun claimLegacySweep(): Boolean = false

    companion object {
        fun markKey(replicaId: String) = "presence:replica:$replicaId"
    }
}
