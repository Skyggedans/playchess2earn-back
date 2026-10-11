package com.playchess2earn.chess

import com.playchess2earn.chess.shared.config.SchedulingConfig
import com.playchess2earn.chess.shared.config.ShedLockConfig
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import net.javacrumbs.shedlock.core.LockConfiguration
import net.javacrumbs.shedlock.spring.ExtendedLockConfigurationExtractor
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.config.EmbeddedValueResolver
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.assertj.AssertableApplicationContext
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.FileSystemResource
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.format.annotation.DurationFormat
import org.springframework.format.datetime.standard.DurationFormatterUtils
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.support.CronExpression
import java.io.File
import java.lang.reflect.Method
import java.time.Duration
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * How long each ShedLock'd job holds its lock (EG-530).
 *
 * ShedLock only keeps two replicas from running a job at the same moment. Each
 * replica ticks on its own clock, from its own boot, so the two are out of
 * phase; a lock let go seconds after the run is free again when the other
 * replica's tick comes, and the job runs twice a period. What makes it run once
 * a period is `lockAtLeastFor`: the lock is held from the start of a run for
 * nearly the whole period, so the other replica's tick finds it taken, and is
 * free again just before the holder's own next tick.
 *
 * Read the way the application reads it: the periods and windows resolved over
 * the main `application.yml` (defaults only, no environment), the windows by
 * ShedLock's own extractor out of the real [ShedLockConfig], which is also
 * where a window ShedLock would refuse at every run shows up.
 *
 * The nine realtime jobs hold no lock by design: they run on every replica
 * ([ScheduledJobPlacementTest]).
 */
class ScheduledJobLockWindowTest {
    @Test
    fun `every job off the realtime scheduler holds a cluster lock`() {
        val unlocked =
            scheduledMethods()
                .filter { it.scheduled.scheduler != SchedulingConfig.REALTIME_SCHEDULER }
                .filter { it.getAnnotation(SchedulerLock::class.java) == null }
                .map { it.where }

        assertThat(unlocked).describedAs("jobs on the shared pool with no @SchedulerLock").containsExactlyInAnyOrderElementsOf(UNLOCKED.keys)
    }

    @Test
    fun `the window reads the same period property as the schedule`() {
        // A window copied from another job with the same default passes every
        // other check here; only a .env that changes one of the two would show
        // it, in production.
        val strays =
            lockedMethods().filter { it.lockName !in EXCEPTIONS }.mapNotNull { method ->
                val lock = method.getAnnotation(SchedulerLock::class.java)
                val period = method.scheduled.fixedRateString.ifEmpty { method.scheduled.fixedDelayString }
                val missing =
                    PLACEHOLDER
                        .findAll(period)
                        .map { it.value }
                        .filterNot { it in lock.lockAtLeastFor && it in lock.lockAtMostFor }
                        .toList()

                "${method.where}: the window does not read $missing".takeIf { missing.isNotEmpty() }
            }

        assertThat(strays).isEmpty()
    }

    @Test
    fun `a job on a fixed period holds its lock for most of the period and lets it go before its next tick`() {
        resolving { jobs -> assertThat(jobs.flatMap { it.fixedPeriodViolations() }).isEmpty() }
    }

    @Test
    fun `the window follows the period when the environment changes the period`() {
        // Ten times every period, through the same keys a .env sets. A window
        // written as a constant stays behind; a ceiling written as a constant
        // falls below the window, and ShedLock then refuses the job at every run.
        resolving(scaledBy = 10) { jobs -> assertThat(jobs.flatMap { it.fixedPeriodViolations() }).isEmpty() }
    }

    @Test
    fun `a cron job holds its lock past the other replica's tick of the same second`() {
        resolving { jobs -> assertThat(jobs.flatMap { it.cronViolations() }).isEmpty() }
    }

    @Test
    fun `every exception is still a locked job`() {
        val locked = lockedMethods().map { it.lockName }

        assertThat(locked).containsAll(EXCEPTIONS.keys)
    }

    /** One locked job as the application would schedule and lock it. */
    private class Job(
        val method: Method,
        val period: Duration?,
        val cron: CronExpression?,
        val lock: LockConfiguration?,
        val refused: String?,
    ) {
        private val where = method.where

        fun fixedPeriodViolations(): List<String> {
            if (period == null) return emptyList()
            if (lock == null) return listOf("$where: ShedLock refuses its lock: $refused")

            val atLeast = lock.lockAtLeastFor
            val atMost = lock.lockAtMostFor
            val mostOfPeriod = period.multipliedBy(4).dividedBy(5)

            return listOfNotNull(
                "$where: lockAtLeastFor $atLeast is under 0.8 of its period $period".takeIf { atLeast < mostOfPeriod },
                "$where: lockAtLeastFor $atLeast is not under its period $period, so the holder skips its own next tick"
                    .takeIf { atLeast >= period },
                "$where: lockAtMostFor $atMost is under lockAtLeastFor $atLeast".takeIf { atMost < atLeast },
            )
        }

        fun cronViolations(): List<String> {
            if (cron == null) return emptyList()
            if (lock == null) return listOf("$where: ShedLock refuses its lock: $refused")

            val atLeast = lock.lockAtLeastFor
            val atMost = lock.lockAtMostFor
            val shortest = shortestGap(cron)

            return listOfNotNull(
                "$where: lockAtLeastFor $atLeast is under ${CRON_WINDOW_MIN}".takeIf { atLeast < CRON_WINDOW_MIN },
                "$where: lockAtLeastFor $atLeast is not under the cron's shortest gap $shortest".takeIf { atLeast >= shortest },
                "$where: lockAtMostFor $atMost is under lockAtLeastFor $atLeast".takeIf { atMost < atLeast },
            )
        }
    }

    /**
     * Resolves every locked job but the exceptions in a context of the real
     * [ShedLockConfig], over the main `application.yml`, each period key
     * multiplied by [scaledBy].
     */
    private fun resolving(
        scaledBy: Long = 1,
        check: (List<Job>) -> Unit,
    ) {
        val methods = lockedMethods().filter { it.lockName !in EXCEPTIONS }

        // Every job resolved: an empty list would pass any rule.
        assertThat(methods).hasSizeGreaterThan(EXCEPTIONS.size)

        ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration::class.java))
            .withUserConfiguration(ShedLockConfig::class.java)
            .withBean(RedisConnectionFactory::class.java, { mock(RedisConnectionFactory::class.java) })
            .withInitializer { context ->
                val sources = context.environment.propertySources

                sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME)
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME)
                sources.addLast(mainApplicationYml())

                if (scaledBy != 1L) {
                    sources.addFirst(MapPropertySource("scaled", scaledPeriods(methods, context.environment::getProperty, scaledBy)))
                }
            }.run { context -> check(methods.map { job(context, it) }) }
    }

    private fun job(
        context: AssertableApplicationContext,
        method: Method,
    ): Job {
        val resolver = EmbeddedValueResolver(context.beanFactory)
        val scheduled = method.scheduled
        val unit = DurationFormat.Unit.fromChronoUnit(scheduled.timeUnit.toChronoUnit())

        fun parse(text: String) = DurationFormatterUtils.detectAndParse(requireNotNull(resolver.resolveStringValue(text)), unit)

        // Read as ScheduledAnnotationBeanPostProcessor reads it.
        val period =
            when {
                scheduled.fixedRateString.isNotEmpty() -> parse(scheduled.fixedRateString)
                scheduled.fixedRate >= 0 -> Duration.of(scheduled.fixedRate, scheduled.timeUnit.toChronoUnit())
                scheduled.fixedDelayString.isNotEmpty() -> parse(scheduled.fixedDelayString)
                scheduled.fixedDelay >= 0 -> Duration.of(scheduled.fixedDelay, scheduled.timeUnit.toChronoUnit())
                else -> null
            }
        val cron = scheduled.cron.takeIf { it.isNotEmpty() }?.let { CronExpression.parse(requireNotNull(resolver.resolveStringValue(it))) }

        return try {
            val lock = context.getBean(ExtendedLockConfigurationExtractor::class.java).getLockConfiguration(Any(), method, arrayOf()).get()

            Job(method, period, cron, lock, null)
        } catch (e: RuntimeException) {
            Job(method, period, cron, null, e.toString())
        }
    }

    /** Each property the period of [methods] reads, at [factor] times its value. */
    private fun scaledPeriods(
        methods: List<Method>,
        valueOf: (String) -> String?,
        factor: Long,
    ): Map<String, Any> =
        methods
            .mapNotNull {
                it.scheduled.fixedRateString
                    .ifEmpty { it.scheduled.fixedDelayString }
                    .ifEmpty { null }
            }.flatMap { PLACEHOLDER.findAll(it) }
            .associate { match ->
                val (key, default) = match.destructured
                val value = requireNotNull(valueOf(key) ?: default.ifEmpty { null }) { "no value for $key" }

                key to
                    if (value.startsWith("P")) {
                        Duration.parse(value).multipliedBy(factor).toString()
                    } else {
                        (value.toLong() * factor).toString()
                    }
            }

    private fun lockedMethods(): List<Method> = scheduledMethods().filter { it.getAnnotation(SchedulerLock::class.java) != null }

    private fun scheduledMethods(): List<Method> =
        production
            .flatMap { it.methods }
            .filter { it.isAnnotatedWith(Scheduled::class.java) }
            .map { it.reflect() as Method }

    private companion object {
        /**
         * Jobs on the shared pool that run on every replica on purpose, by
         * `Class.method`, each with the reason. The GeoIP reload is the first
         * candidate: EG-522 moves it here and out of [EXCEPTIONS].
         */
        val UNLOCKED: Map<String, String> = emptyMap()

        /** Locked jobs whose window is not checked, each with the reason. */
        val EXCEPTIONS: Map<String, String> =
            mapOf(
                "geoDatabaseReload" to
                    "EG-522: each replica reads its own copy of the GeoIP database, so every replica must reload it; " +
                    "the lock is the bug there, and its window does not matter until it goes",
            )

        /** Both replicas fire a cron in the same second; the window has to outlast the skew and the run. */
        val CRON_WINDOW_MIN: Duration = Duration.ofMinutes(1)

        val PLACEHOLDER = Regex("\\$\\{([^:}]+):?([^}]*)}")

        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")

        // Read from the source tree: on the test classpath `application.yml` is
        // src/test/resources' copy, which replaces this one instead of merging.
        fun mainApplicationYml() =
            YamlPropertySourceLoader()
                .load("main application.yml", FileSystemResource(File("src/main/resources/application.yml")))
                .single()

        val Method.scheduled: Scheduled get() = getAnnotation(Scheduled::class.java)

        val Method.lockName: String get() = getAnnotation(SchedulerLock::class.java).name

        val Method.where: String get() = "${declaringClass.simpleName}.$name"

        /** The shortest time between two fires of [cron] over a year of them. */
        fun shortestGap(cron: CronExpression): Duration =
            generateSequence(cron.next(ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC))) { cron.next(it) }
                .take(400)
                .zipWithNext { a, b -> Duration.between(a, b) }
                .min()
    }
}
