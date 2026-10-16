package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.security.WebSecurityTestContext
import com.playchess2earn.chess.shared.security.securedMvc
import com.playchess2earn.chess.shared.security.signedInAs
import com.playchess2earn.chess.sponsor.dto.SponsorPendingBrandDto
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.reset
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.context.WebApplicationContext

/**
 * The admin page's queue of brands waiting for a person, asked through the
 * app's real security chain with callers of different roles (EG-608).
 *
 * `/admin` has no blanket rule, so a new admin route that nobody lists falls
 * to the plain "signed in" catch-all and a player could read the queue. The
 * 403 here is what says the route was listed.
 */
@SpringJUnitWebConfig(WebSecurityTestContext::class, SponsorAdminControllerTest.Beans::class)
class SponsorAdminControllerTest {
    @Configuration
    @Import(SponsorAdminController::class)
    class Beans {
        @Bean
        fun sponsorService(): SponsorService = mock(SponsorService::class.java)

        @Bean
        fun sponsorQuizService(): SponsorQuizService = mock(SponsorQuizService::class.java)

        @Bean
        fun userService(): UserService = mock(UserService::class.java)
    }

    @Autowired
    private lateinit var context: WebApplicationContext

    @Autowired
    private lateinit var sponsorService: SponsorService

    private lateinit var mvc: MockMvc

    private val wire = JacksonMapper().mapper()

    @BeforeEach
    fun setUp() {
        reset(sponsorService)
        mvc = securedMvc(context)
    }

    @Test
    fun `an admin reads the brands waiting for review in the order the service gives them, as the contract names them`() {
        given(sponsorService.pendingBrands()).willReturn(
            listOf(
                SponsorPendingBrandDto(
                    slug = "nordwing-aviation",
                    name = "Nordwing Aviation",
                    logoUrl = "https://cdn.example/n.png",
                    accent = "#112233",
                    website = "https://nordwing.example",
                    category = "TRAVEL",
                    categoryLabel = "Aviation · travel",
                    categoryPolicy = "ALLOWED",
                    submittedAt = 1_760_000_000_000L,
                    members = 2,
                ),
            ),
        )

        val body =
            mvc
                .perform(get("/admin/sponsors/pending").accept(MediaType.APPLICATION_JSON).signedInAs("USER", "ADMIN"))
                .andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        val row = wire.readTree(body).single()

        assertThat(row.fieldNames().asSequence().toSet())
            .containsExactlyInAnyOrder(
                "slug", "name", "logoUrl", "accent", "website", "category", "categoryLabel", "categoryPolicy",
                "submittedAt", "members",
            )
        assertThat(row["slug"].asText()).isEqualTo("nordwing-aviation")
        // A bare integer, never an object: there is no JSR-310 module on the wire.
        assertThat(row["submittedAt"].isIntegralNumber).isTrue()
        assertThat(row["submittedAt"].asLong()).isEqualTo(1_760_000_000_000L)
        assertThat(row["members"].asInt()).isEqualTo(2)
    }

    @Test
    fun `a signed-in player is refused the queue and the service is never asked`() {
        mvc
            .perform(get("/admin/sponsors/pending").accept(MediaType.APPLICATION_JSON).signedInAs("USER"))
            .andExpect(status().isForbidden)

        verifyNoInteractions(sponsorService)
    }

    @Test
    fun `a moderator is not an admin and is refused the queue too`() {
        mvc
            .perform(get("/admin/sponsors/pending").accept(MediaType.APPLICATION_JSON).signedInAs("USER", "MODERATOR"))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `a signed-out visitor is asked to sign in`() {
        mvc
            .perform(get("/admin/sponsors/pending").accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isUnauthorized)
    }
}
