package com.playchess2earn.chess.shared.config

import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * Tasks the pool can still take before it refuses one: its idle threads'
 * worth is left out, so this errs low. Summed as a Long: an unbounded pool
 * reports Int.MAX_VALUE for both, and the Int sum would wrap to "no room".
 */
fun ThreadPoolTaskExecutor.room(): Int {
    val threads = (maxPoolSize - poolSize).coerceAtLeast(0).toLong()
    val queue = (queueCapacity - queueSize).coerceAtLeast(0).toLong()

    return (threads + queue).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}
