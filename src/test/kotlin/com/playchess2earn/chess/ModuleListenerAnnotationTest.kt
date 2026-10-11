package com.playchess2earn.chess

import com.playchess2earn.chess.shared.config.AsyncConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.type.filter.TypeFilter
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.scheduling.annotation.Async
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.lang.reflect.Method

/**
 * A `@TransactionalEventListener` may not also carry a plain `@Transactional`.
 *
 * Spring refuses it outright — `@TransactionalEventListener method must not be
 * annotated with @Transactional unless when declared as REQUIRES_NEW or
 * NOT_SUPPORTED` — and it refuses at context refresh, which takes the whole
 * application down on startup rather than failing one request.
 *
 * `@ApplicationModuleListener` is a meta-annotation for
 * `@TransactionalEventListener` + `@Async` + `@Transactional(REQUIRES_NEW)`, so
 * it already has the transaction. Adding another one is easy to do, reads as
 * harmless, and is fatal.
 *
 * Checked by reflection rather than by standing an application context up:
 * there is no `@SpringBootTest` in this suite — every service is instantiated
 * directly — so nothing else here would ever notice. This is the cheap guard
 * that closes that gap for the one mistake that has actually been made.
 */
class ModuleListenerAnnotationTest {
    private val scanner =
        ClassPathScanningCandidateComponentProvider(false).apply {
            addIncludeFilter(TypeFilter { _, _ -> true })
        }

    @Test
    fun `no module listener carries a transaction that would refuse to start`() {
        val offenders =
            scanner
                .findCandidateComponents(BASE_PACKAGE)
                .mapNotNull { runCatching { Class.forName(it.beanClassName!!) }.getOrNull() }
                .flatMap { type -> runCatching { type.declaredMethods.toList() }.getOrDefault(emptyList()) }
                .filter { it.isAnnotationPresent(ApplicationModuleListener::class.java) }
                .filter { method ->
                    val transactional = method.getAnnotation(Transactional::class.java) ?: return@filter false

                    transactional.propagation != Propagation.REQUIRES_NEW &&
                        transactional.propagation != Propagation.NOT_SUPPORTED
                }.map { "${it.declaringClass.simpleName}.${it.name}" }

        assertThat(offenders)
            .`as`(
                "@ApplicationModuleListener already means @Transactional(REQUIRES_NEW); " +
                    "a second one overrides it and stops the context from starting",
            ).isEmpty()
    }

    /**
     * Whatever names its pool in `@Async` names one [AsyncConfig] declares.
     *
     * The name is looked up when the first task arrives, not at boot: for a
     * listener, a pool that is not there fails every delivery of its event,
     * and every resubmission, until the publication is dead (EG-510). The game
     * start names its pool so (EG-525), as the LiveKit listeners name theirs
     * (EG-524).
     */
    @Test
    fun `every pool an async method names is one the async configuration declares`() {
        val pools =
            AsyncConfig::class.java.declaredMethods
                .mapNotNull { it.getAnnotation(Bean::class.java) }
                .flatMap { it.name.toList() }
                .toSet()

        val named =
            methods().mapNotNull { method ->
                AnnotatedElementUtils
                    .findMergedAnnotation(method, Async::class.java)
                    ?.value
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { "${method.declaringClass.simpleName}.${method.name} → $it" to it }
            }

        assertThat(named).`as`("async methods that name a pool").isNotEmpty()
        assertThat(named.filter { (_, pool) -> pool !in pools }.map { it.first })
            .`as`("naming a pool AsyncConfig does not declare (it has %s)", pools)
            .isEmpty()
    }

    @Test
    fun `the scan actually reaches the listeners it is meant to police`() {
        // A guard that quietly matches nothing is worse than no guard: this
        // pins that the scan really does see the module listeners.
        val listeners =
            scanner
                .findCandidateComponents(BASE_PACKAGE)
                .mapNotNull { runCatching { Class.forName(it.beanClassName!!) }.getOrNull() }
                .flatMap { type -> runCatching { type.declaredMethods.toList() }.getOrDefault(emptyList()) }
                .count { it.isAnnotationPresent(ApplicationModuleListener::class.java) }

        assertThat(listeners).isGreaterThan(5)
    }

    private fun methods(): List<Method> =
        scanner
            .findCandidateComponents(BASE_PACKAGE)
            .mapNotNull { runCatching { Class.forName(it.beanClassName!!) }.getOrNull() }
            .flatMap { type -> runCatching { type.declaredMethods.toList() }.getOrDefault(emptyList()) }

    private companion object {
        const val BASE_PACKAGE = "com.playchess2earn.chess"
    }
}
