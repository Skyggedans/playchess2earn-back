package com.playchess2earn.chess.shared.event.txboundary

import org.springframework.context.ApplicationEventPublisher
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener

/*
 * Publishers [com.playchess2earn.chess.shared.event.TransactionalPublishingTest]
 * reads to show the guard sees what it should: one of each shape, inside a
 * transaction and out of one. Never instantiated.
 */

/** Heard by a module listener: only a transaction delivers it. */
data class Nudged(
    val id: Long,
)

/** Heard only by a listener with `fallbackExecution`: delivered with or without one. */
data class Pushed(
    val id: Long,
)

/** Heard by a module listener that itself publishes. */
data class Settled(
    val id: Long,
)

class Listeners(
    private val publisher: ApplicationEventPublisher,
) {
    @ApplicationModuleListener
    fun on(event: Nudged) = Unit

    @TransactionalEventListener(fallbackExecution = true)
    fun on(event: Pushed) = Unit

    /** `REQUIRES_NEW`: a listener's own transaction. */
    @ApplicationModuleListener
    fun on(event: Settled) {
        publisher.publishEvent(Nudged(event.id))
    }
}

class ScheduledPublisher(
    private val publisher: ApplicationEventPublisher,
) {
    @Scheduled(fixedRate = 1_000)
    fun nudge() {
        publisher.publishEvent(Nudged(1))
    }

    @Scheduled(fixedRate = 1_000)
    fun push() {
        publisher.publishEvent(Pushed(1))
    }
}

class TransactionalPublisher(
    private val publisher: ApplicationEventPublisher,
) {
    @Transactional
    fun save() {
        publisher.publishEvent(Nudged(2))
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun detached() {
        publisher.publishEvent(Nudged(3))
    }
}

/** The annotation on the class covers every public method. */
@Transactional
class TransactionalClass(
    private val publisher: ApplicationEventPublisher,
) {
    fun save() {
        publisher.publishEvent(Nudged(4))
    }
}

class HelperPublisher(
    private val publisher: ApplicationEventPublisher,
) {
    @Transactional
    fun commit() = announce()

    fun afterwards() = announce()

    private fun announce() {
        publisher.publishEvent(Nudged(5))
    }
}

interface NudgePort {
    fun nudge()
}

class NudgeAdapter(
    private val publisher: ApplicationEventPublisher,
) : NudgePort {
    override fun nudge() {
        publisher.publishEvent(Nudged(6))
    }
}

class PortCaller(
    private val port: NudgePort,
) {
    @Transactional
    fun call() = port.nudge()
}
