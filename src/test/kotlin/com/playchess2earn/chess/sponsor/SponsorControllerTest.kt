package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.security.WebSecurityTestContext
import com.playchess2earn.chess.shared.security.securedMvc
import com.playchess2earn.chess.sponsor.dto.SponsorBeaconEventDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.reset
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.context.WebApplicationContext

/**
 * The public sponsor routes, asked by a signed-out visitor through the app's
 * real security chain.
 *
 * The mission catalog is on the showcase (EG-599): the page a prospective
 * sponsor reads before they have an account shows what a brand may buy. It is
 * a literal under `/sponsors`, where `{slug}` would otherwise take it for a
 * brand called "mission-templates".
 */
@SpringJUnitWebConfig(WebSecurityTestContext::class, SponsorControllerTest.Beans::class)
class SponsorControllerTest {
    @Configuration
    @Import(SponsorController::class)
    class Beans {
        @Bean
        fun sponsorService(): SponsorService = mock(SponsorService::class.java)

        @Bean
        fun sponsorQueryService(): SponsorQueryService = mock(SponsorQueryService::class.java)

        @Bean
        fun sponsorAnalyticsService(): SponsorAnalyticsService = mock(SponsorAnalyticsService::class.java)

        @Bean
        fun sponsorBeaconService(): SponsorBeaconService = mock(SponsorBeaconService::class.java)

        @Bean
        fun missionCatalog() = MissionCatalog(SponsorProperties())
    }

    @Autowired
    private lateinit var context: WebApplicationContext

    @Autowired
    private lateinit var sponsorQueryService: SponsorQueryService

    @Autowired
    private lateinit var beaconService: SponsorBeaconService

    private lateinit var mvc: MockMvc

    private val wire = JacksonMapper().mapper()

    @BeforeEach
    fun setUp() {
        reset(sponsorQueryService, beaconService)
        mvc = securedMvc(context)
    }

    @Test
    fun `a signed-out visitor reads the whole mission catalog with its trigger, reward and cap`() {
        val body =
            mvc
                // As the client asks. Without Boot's converter ordering this bare
                // context would otherwise answer in XML, which is on the classpath.
                .perform(get("/sponsors/mission-templates").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        // An unlucky slug would have been answered by the brand page: 200 and
        // nothing in it.
        val rows = if (body.isBlank()) emptyList() else wire.readTree(body).toList()

        assertThat(rows.map { it["template"].asText() })
            .containsExactlyInAnyOrderElementsOf(MissionTemplate.entries.map { it.name })
        assertThat(rows).allSatisfy({
            val template = MissionTemplate.valueOf(it["template"].asText())

            assertThat(it["trigger"]?.asText()).isEqualTo(template.source.name)
            assertThat(it["reward"]?.asText()).isEqualTo(if (template == MissionTemplate.BRAND_QUIZ) "PROMO_CODE" else "CASH")
            assertThat(it["capPerPlayer"]?.asInt()).isEqualTo(1)
        })

        // The literal is the catalog, not a brand with an unlucky name.
        verifyNoInteractions(sponsorQueryService)
    }

    @Test
    fun `a real brand's slug still opens its page next to the literal`() {
        mvc
            .perform(get("/sponsors/nordwing-aviation"))
            .andExpect(status().isOk)

        verify(sponsorQueryService).publicPage("nordwing-aviation")
    }

    @Test
    fun `a signed-out visitor's beacon batch is answered 204 and handed over with the caller's address and agent`() {
        mvc
            .perform(
                post("/sponsors/beacon")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("User-Agent", "Firefox")
                    .header("X-Forwarded-For", "203.0.113.7")
                    .content("""{"events":[{"brand":"nordwing","placement":"tournamentHero","kind":"impression"}]}"""),
            ).andExpect(status().isNoContent)

        verify(beaconService).record(
            listOf(SponsorBeaconEventDto(brand = "nordwing", placement = "tournamentHero", kind = "impression")),
            "203.0.113.7",
            "Firefox",
        )
    }
}
