package com.playchess2earn.chess.analysis

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * The recovery runs on one replica at a time, on a schedule, and never at boot
 * (EG-529).
 *
 * It used to be every JVM's `ApplicationReadyEvent` listener: two replicas
 * booting together each re-queued the whole cluster's PENDING rows, and one
 * exception out of it was "Application run failed" and a restart loop. The
 * size of the backlog must have nothing to do with whether the app starts.
 */
class GameAnalysisRecoveryScheduleTest {
    private val analysisBeans: List<Class<*>> =
        ClassPathScanningCandidateComponentProvider(false)
            .apply { addIncludeFilter(AnnotationTypeFilter(Component::class.java)) }
            .findCandidateComponents("com.playchess2earn.chess.analysis")
            .map { Class.forName(it.beanClassName) }

    @Test
    fun `the scan reaches the analysis beans`() {
        assertThat(analysisBeans).contains(GameAnalysisService::class.java, GameAnalysisRecoverySchedule::class.java)
    }

    @Test
    fun `no analysis bean does any work when its JVM becomes ready`() {
        val readyListeners =
            analysisBeans.flatMap { bean ->
                bean.declaredMethods
                    .filter { method ->
                        val listener = AnnotatedElementUtils.findMergedAnnotation(method, EventListener::class.java)
                        val heard =
                            listener?.let {
                                it.classes.toList() + it.value.toList() +
                                    method.parameterTypes.map { type ->
                                        type.kotlin
                                    }
                            }

                        heard != null && ApplicationReadyEvent::class in heard
                    }.map { "${bean.simpleName}.${it.name}" }
            }

        assertThat(readyListeners).isEmpty()
    }

    @Test
    fun `the recovery runs on a schedule of its own, under a cluster-wide lock`() {
        val recover = GameAnalysisRecoverySchedule::class.java.getMethod("recover")
        val scheduled = AnnotatedElementUtils.findMergedAnnotation(recover, Scheduled::class.java)
        val lock = AnnotatedElementUtils.findMergedAnnotation(recover, SchedulerLock::class.java)

        assertThat(scheduled).isNotNull
        assertThat(scheduled!!.fixedRateString).contains("analysis.recovery.rate")
        assertThat(lock).isNotNull
        // Not the anti-cheat sweep's lock: that sweep is off with the anti-cheat,
        // and a round a player asked for must recover either way.
        assertThat(lock!!.name).isEqualTo("gameAnalysisRecovery")
    }

    @Test
    fun `a pass asks the service to recover`() {
        val service = mock(GameAnalysisService::class.java)

        GameAnalysisRecoverySchedule(service).recover()

        verify(service).recoverPendingAnalyses()
    }

    @Test
    fun `a pass that fails is logged, not thrown into the scheduler`() {
        val service = mock(GameAnalysisService::class.java)
        given(service.recoverPendingAnalyses()).willAnswer { throw IllegalStateException("database down") }

        assertThatCode { GameAnalysisRecoverySchedule(service).recover() }.doesNotThrowAnyException()
    }
}
