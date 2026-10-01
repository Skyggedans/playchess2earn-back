package com.playchess2earn.chess

import com.playchess2earn.chess.game.GameService
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaCodeUnit
import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.cache.annotation.CacheEvict
import org.springframework.cache.annotation.CachePut
import org.springframework.cache.annotation.Cacheable

/**
 * A Spring cache is worth evicting only if something fills it.
 *
 * `users_cache` had one filler, `UserService.getByEmail`, and it lost its last
 * caller in the Kotlin migration (f8f1378). The cache stayed empty from then on,
 * while four `@CacheEvict(allEntries = true)` went on clearing it after every rated
 * game, onboarding and account link. RedisCacheManager clears a cache with
 * `KEYS <name>::*` by default, a walk over the whole Redis keyspace. Nothing failed,
 * so nothing noticed.
 *
 * Checked on bytecode with ArchUnit, over the cache annotations only: a cache used
 * by hand through `CacheManager.getCache(...)` is outside it.
 */
class CacheFillersTest {
    @Test
    fun `every cache filler is called from somewhere`() {
        val fillers = fillersOf(production)

        // The scan itself has to work: it must see a filler known to exist.
        assertThat(fillers.map { it.fullName }).contains("${GameService::class.java.name}.getGame(java.lang.String)")

        assertThat(fillers.filter { it.callers().isEmpty() }.map { it.fullName })
            .`as`("a @Cacheable or @CachePut method nobody calls fills nothing")
            .isEmpty()
    }

    @Test
    fun `every evicted cache has a filler that somebody calls`() {
        assertThat(evictedButNeverFilled(production)).isEmpty()
    }

    @Test
    fun `an eviction of a cache nothing fills is caught`() {
        // Production may have no eviction left to check; this keeps the check honest.
        val ghost = ClassFileImporter().importClasses(GhostCache::class.java)

        assertThat(evictedButNeverFilled(ghost)).containsExactly("ghost_cache")
    }

    /** An eviction whose only filler is never called: the users_cache shape. */
    @Suppress("unused")
    private class GhostCache {
        @CacheEvict("ghost_cache", allEntries = true)
        fun forget() = Unit

        @Cacheable("ghost_cache")
        fun neverCalled(): String = ""
    }

    private companion object {
        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")

        fun fillersOf(classes: JavaClasses): List<JavaMethod> =
            classes
                .flatMap { it.methods }
                .filter { it.isAnnotatedWith(Cacheable::class.java) || it.isAnnotatedWith(CachePut::class.java) }

        fun JavaMethod.callers(): Set<JavaCodeUnit> = accessesToSelf.map { it.origin }.filter { it != this }.toSet()

        fun JavaMethod.cacheNames(): Set<String> =
            buildSet {
                tryGetAnnotationOfType(Cacheable::class.java).ifPresent { addAll(it.value + it.cacheNames) }
                tryGetAnnotationOfType(CachePut::class.java).ifPresent { addAll(it.value + it.cacheNames) }
            }

        fun evictedButNeverFilled(classes: JavaClasses): Set<String> {
            val filled = fillersOf(classes).filter { it.callers().isNotEmpty() }.flatMap { it.cacheNames() }.toSet()
            val evicted =
                classes
                    .flatMap { it.methods }
                    .mapNotNull { it.tryGetAnnotationOfType(CacheEvict::class.java).orElse(null) }
                    .flatMap { (it.value + it.cacheNames).toList() }
                    .toSet()

            return evicted - filled
        }
    }
}
