package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.shared.web.StompPushes
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.modulith.events.IncompleteEventPublications
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component
import java.time.Clock

/** Scaffolding (EG-510, RED): resubmits everything incomplete, as Modulith's replay at boot did. */
@Component
class EventPublicationResubmission(
    private val publications: IncompleteEventPublications,
    @Suppress("unused") private val attempts: EventPublicationAttempts,
    @Suppress("unused") private val pushes: StompPushes,
    @param:Qualifier("asyncExecutor") @Suppress("unused") private val asyncExecutor: ThreadPoolTaskExecutor,
    @Suppress("unused") private val properties: EventResubmissionProperties,
    @Suppress("unused") registry: MeterRegistry,
    @Suppress("unused") private val clock: Clock,
) {
    fun onApplicationReady() = Unit

    fun resubmit() {
        publications.resubmitIncompletePublications { true }
    }
}
