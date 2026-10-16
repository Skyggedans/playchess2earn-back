package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.security.WebSecurityTestContext
import com.playchess2earn.chess.shared.security.securedMvc
import com.playchess2earn.chess.shared.security.signedInAs
import com.playchess2earn.chess.sponsor.dto.MediaConsentOfferDto
import com.playchess2earn.chess.sponsor.dto.SponsorConsentDto
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.reset
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.context.WebApplicationContext

/**
 * A prize winner's media consents on the wire (EG-604), through the app's real
 * security chain: the offers on the event page, the grant, and the withdrawal
 * every consent shares.
 */
@SpringJUnitWebConfig(WebSecurityTestContext::class, MissionControllerTest.Beans::class)
class MissionControllerTest {
    @Configuration
    @Import(MissionController::class)
    class Beans {
        @Bean
        fun missionService(): MissionService = mock(MissionService::class.java)

        @Bean
        fun sponsorQuizService(): SponsorQuizService = mock(SponsorQuizService::class.java)

        @Bean
        fun sponsorConsentService(): SponsorConsentService = mock(SponsorConsentService::class.java)

        @Bean
        fun userService(): UserService = mock(UserService::class.java)
    }

    @Autowired
    private lateinit var context: WebApplicationContext

    @Autowired
    private lateinit var consentService: SponsorConsentService

    @Autowired
    private lateinit var userService: UserService

    private lateinit var mvc: MockMvc

    private val wire = JacksonMapper().mapper()

    /** Mockito's matchers are declared platform-nullable; Kotlin needs telling. */
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        reset(consentService, userService)
        given(userService.getAuthenticatedUser(nn(any()))).willReturn(testUser(CALLER_ID, "a.holm"))
        mvc = securedMvc(context)
    }

    @Test
    fun `the offers for an event come back as the contract names them, in the service's order`() {
        given(consentService.mediaOffers(CALLER_ID, "t-autumn")).willReturn(
            listOf(
                offer("WINNER_BADGE", "nickname,avatar,placing"),
                offer("NAME_IN_MEDIA", "nickname,placing", consentId = 41L, grantedAt = 1_760_000_000_000L),
            ),
        )

        val body =
            mvc
                .perform(
                    get("/missions/media-consents")
                        .param("tournamentId", "t-autumn")
                        .accept(MediaType.APPLICATION_JSON)
                        .signedInAs("USER"),
                ).andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        val rows = wire.readTree(body).toList()

        assertThat(rows.map { it["purpose"].asText() }).containsExactly("WINNER_BADGE", "NAME_IN_MEDIA")
        assertThat(
            rows
                .first()
                .fieldNames()
                .asSequence()
                .toSet(),
        ).containsExactlyInAnyOrder(
            "campaignId",
            "sponsorSlug",
            "sponsorName",
            "tournamentId",
            "place",
            "purpose",
            "shares",
            "text",
            "textVersion",
            "granted",
            "consentId",
            "grantedAt",
        )
        assertThat(rows.first()["consentId"].isNull).isTrue()
        assertThat(rows.last()["consentId"].asLong()).isEqualTo(41L)
        // A bare integer, never an object: there is no JSR-310 module on the wire.
        assertThat(rows.last()["grantedAt"].isIntegralNumber).isTrue()
        assertThat(rows.last()["place"].asInt()).isEqualTo(2)
    }

    @Test
    fun `agreeing passes the campaign, the purpose and where it came from, and answers the consent`() {
        given(consentService.grantMedia(anyLong(), anyLong(), anyString(), anyString())).willReturn(consent())

        val body =
            mvc
                .perform(
                    post("/missions/media-consents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""{"campaignId": 12, "purpose": "NAME_IN_MEDIA"}""")
                        .header(HttpHeaders.USER_AGENT, "test-agent")
                        .accept(MediaType.APPLICATION_JSON)
                        .signedInAs("USER"),
                ).andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        verify(consentService).grantMedia(CALLER_ID, 12L, "NAME_IN_MEDIA", "web:test-agent")

        val row = wire.readTree(body)

        assertThat(row.fieldNames().asSequence().toSet())
            .containsExactlyInAnyOrder(
                "id",
                "sponsorSlug",
                "sponsorName",
                "purpose",
                "shares",
                "text",
                "textVersion",
                "grantedAt",
                "withdrawnAt",
                "nickname",
                "campaignId",
            )
        assertThat(row["campaignId"].asLong()).isEqualTo(12L)
        assertThat(row["grantedAt"].isIntegralNumber).isTrue()
    }

    @Test
    fun `a body without a campaign is refused before the service is asked`() {
        mvc
            .perform(
                post("/missions/media-consents")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"purpose": "WINNER_BADGE"}""")
                    .accept(MediaType.APPLICATION_JSON)
                    .signedInAs("USER"),
            ).andExpect(status().isBadRequest)

        verifyNoInteractions(consentService)
    }

    @Test
    fun `a media consent is withdrawn through the endpoint every consent uses`() {
        given(consentService.withdraw(CALLER_ID, 41L)).willReturn(consent(withdrawnAt = 1_760_000_100_000L))

        val body =
            mvc
                .perform(delete("/missions/consents/41").accept(MediaType.APPLICATION_JSON).signedInAs("USER"))
                .andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        assertThat(wire.readTree(body)["withdrawnAt"].asLong()).isEqualTo(1_760_000_100_000L)
    }

    @Test
    fun `a signed-out visitor is asked to sign in for the offers and the grant`() {
        mvc
            .perform(get("/missions/media-consents").param("tournamentId", "t-autumn"))
            .andExpect(status().isUnauthorized)
        mvc
            .perform(
                post("/missions/media-consents")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"campaignId": 12, "purpose": "NAME_IN_MEDIA"}"""),
            ).andExpect(status().isUnauthorized)

        verifyNoInteractions(consentService)
    }

    private fun offer(
        purpose: String,
        shares: String,
        consentId: Long? = null,
        grantedAt: Long? = null,
    ) = MediaConsentOfferDto(
        campaignId = 12L,
        sponsorSlug = "nordwing",
        sponsorName = "NORDWING",
        tournamentId = "t-autumn",
        place = 2,
        purpose = purpose,
        shares = shares,
        text = "You agree that NORDWING may …",
        textVersion = "2026-10-16",
        granted = consentId != null,
        consentId = consentId,
        grantedAt = grantedAt,
    )

    private fun consent(withdrawnAt: Long? = null) =
        SponsorConsentDto(
            id = 41L,
            sponsorSlug = "nordwing",
            sponsorName = "NORDWING",
            purpose = "NAME_IN_MEDIA",
            shares = "nickname,placing",
            text = "You agree that NORDWING may name you …",
            textVersion = "2026-10-16",
            grantedAt = 1_760_000_000_000L,
            withdrawnAt = withdrawnAt,
            campaignId = 12L,
        )

    private companion object {
        const val CALLER_ID = 2L
    }
}
