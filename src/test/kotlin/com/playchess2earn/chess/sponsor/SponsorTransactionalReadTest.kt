package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.transaction.annotation.Transactional
import java.lang.reflect.Modifier

/**
 * Every entry point into the sponsor module runs inside a transaction.
 *
 * `spring.jpa.open-in-view` is **false**, so a service method without one hands
 * its mapper detached entities. `SponsorMember.user` and `SponsorCampaignEvent`'s
 * campaign are lazy proxies, and a mapper reading a nickname off a detached one
 * throws `LazyInitializationException` — a 500 on a page that looks perfectly
 * fine in every unit test, because those use in-memory fakes and a fake has no
 * session to be outside of.
 *
 * That is not hypothetical: `SponsorService.brand` and `SponsorService.myBrands`
 * shipped without one, and `GET /brands` and `GET /brands/{slug}` 500'd for
 * every brand that had a member. It took a browser to find it.
 *
 * A reflection test rather than an integration one, for the reason
 * `ModuleListenerAnnotationTest` gives about its own rule: the invariant is
 * "the annotation is there", it is cheap to check, and the failure it prevents
 * is expensive and silent.
 */
class SponsorTransactionalReadTest {
    private val services = listOf(
        SponsorService::class.java,
        SponsorQueryService::class.java,
        SponsorCampaignService::class.java,
        MissionService::class.java,
        SponsorStatementService::class.java,
        UserSponsorAdapter::class.java,
    )

    @Test
    fun `no public service method can run outside a transaction`() {
        val loose = services.flatMap { service ->
            val onClass = service.isAnnotationPresent(Transactional::class.java)

            service.declaredMethods
                .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
                .filterNot { onClass || it.isAnnotationPresent(Transactional::class.java) }
                .map { "${service.simpleName}.${it.name}" }
        }

        assertThat(loose)
            .withFailMessage(
                "These run outside a transaction. With open-in-view off, any lazy " +
                    "association they map throws LazyInitializationException at " +
                    "request time and no unit test can see it: %s",
                loose,
            )
            .isEmpty()
    }

    @Test
    fun `a read-only service says so, so a stray write cannot slip through`() {
        // Class-level readOnly is the cheap half of the guard: a write method
        // that forgot its own @Transactional fails loudly instead of silently
        // not persisting.
        listOf(SponsorService::class.java, SponsorQueryService::class.java, SponsorStatementService::class.java).forEach { service ->
            val annotation = service.getAnnotation(Transactional::class.java)

            assertThat(annotation).isNotNull()
            assertThat(annotation.readOnly).isTrue()
        }
    }
}
