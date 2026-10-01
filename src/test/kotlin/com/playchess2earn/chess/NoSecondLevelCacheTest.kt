package com.playchess2earn.chess

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMembers
import jakarta.persistence.Cacheable
import jakarta.persistence.Entity
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.annotations.Cache
import org.hibernate.boot.registry.BootstrapServiceRegistryBuilder
import org.hibernate.boot.registry.selector.spi.StrategySelector
import org.hibernate.cache.spi.RegionFactory
import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.io.FileSystemResource
import java.io.File
import org.springframework.cache.annotation.Cacheable as SpringCacheable

/**
 * There is no Hibernate second-level cache, and these keep it that way (EG-459).
 *
 * It was Ehcache on each JVM's heap with no configuration file, so every region
 * was made on the fly: unbounded and eternal. Production runs two replicas, and
 * a node's cached copy never hears about a write on the other one. Game and
 * GameMove left it first (EG-450; Game's KDoc says what the stale copies did).
 * ChatMessage was the last entity in it, and all the cache saved there was a
 * primary-key select when a message is loaded by id: a reply's quote, a report.
 *
 * The caches every replica shares are Spring's, in Redis (`RedisConfig`), and
 * nothing here touches them.
 */
class NoSecondLevelCacheTest {
    @Test
    fun `no entity is in the second-level cache`() {
        noClasses()
            .should()
            .beAnnotatedWith(Cache::class.java)
            .orShould()
            .beAnnotatedWith(Cacheable::class.java)
            .because(
                "the second-level cache was per JVM, unbounded and eternal, and stale across the two " +
                    "replicas; the shared caches are Spring's, in Redis",
            ).check(production)

        noMembers()
            .should()
            .beAnnotatedWith(Cache::class.java)
            .because("a cached collection is a second-level region of its own")
            .check(production)
    }

    @Test
    fun `no entity carries Spring's @Cacheable, which only looks like caching`() {
        noClasses()
            .that()
            .areAnnotatedWith(Entity::class.java)
            .should()
            .beAnnotatedWith(SpringCacheable::class.java)
            .because(
                "an entity is not a Spring bean, so Spring's @Cacheable on it caches nothing; it sat on " +
                    "Game, GameMove and ChatMessage next to the real @Cache and read as if it did",
            ).check(production)
    }

    @Test
    fun `the configuration switches the second-level cache off`() {
        val base = settingsOf(File(MAIN_RESOURCES, "application.yml"))

        // Explicit rather than absent: with no setting, Hibernate switches the
        // cache on by itself as soon as it finds exactly one provider.
        assertThat(base[SECOND_LEVEL_CACHE]).isEqualTo("false")

        val everyProfile = configFiles().flatMap { settingsOf(it).entries }

        assertThat(everyProfile.filter { it.key == SECOND_LEVEL_CACHE }.map { it.value }).containsOnly("false")
        assertThat(everyProfile.map { it.key }.filter { "region.factory_class" in it || "javax.cache" in it })
            .`as`("a region factory or a JCache provider is configuration for a cache that is not there")
            .isEmpty()
    }

    @Test
    fun `Hibernate finds no cache provider it could switch on by itself`() {
        // The fallback the explicit `false` above guards against, closed off in
        // the build as well: hibernate-jcache and Ehcache are not dependencies.
        BootstrapServiceRegistryBuilder().build().use { registry ->
            val providers =
                registry
                    .requireService(StrategySelector::class.java)
                    .getRegisteredStrategyImplementors(RegionFactory::class.java)

            assertThat(providers).isEmpty()
        }
    }

    private companion object {
        const val SECOND_LEVEL_CACHE = "spring.jpa.properties.hibernate.cache.use_second_level_cache"

        // Read from the source tree: on the test classpath `application.yml` is
        // src/test/resources' copy, which replaces this one instead of merging.
        val MAIN_RESOURCES = File("src/main/resources")

        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")

        fun configFiles(): List<File> =
            MAIN_RESOURCES
                .listFiles { file -> file.name.matches(Regex("application(-.+)?\\.ya?ml")) }
                .orEmpty()
                .toList()

        fun settingsOf(file: File): Map<String, String> =
            YamlPropertySourceLoader()
                .load(file.name, FileSystemResource(file))
                .filterIsInstance<EnumerablePropertySource<*>>()
                .flatMap { source -> source.propertyNames.map { it to source.getProperty(it).toString() } }
                .toMap()
    }
}
