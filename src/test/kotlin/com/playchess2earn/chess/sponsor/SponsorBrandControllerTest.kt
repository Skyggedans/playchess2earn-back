package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.WebSecurityTestContext
import com.playchess2earn.chess.shared.security.securedMvc
import com.playchess2earn.chess.shared.security.signedInAs
import com.playchess2earn.chess.shared.web.ResponseHeaders
import com.playchess2earn.chess.sponsor.dto.SponsorAvailableEventDto
import com.playchess2earn.chess.sponsor.dto.SponsorCampaignDto
import com.playchess2earn.chess.sponsor.dto.SponsorConsentDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionCreateDto
import com.playchess2earn.chess.sponsor.dto.SponsorMissionDto
import com.playchess2earn.chess.sponsor.dto.SponsorStatementPageDto
import com.playchess2earn.chess.sponsor.dto.SponsorStatementRowDto
import com.playchess2earn.chess.sponsor.dto.SponsorTournamentRowDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.tournament.EventClass
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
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
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.context.WebApplicationContext
import java.math.BigDecimal

/**
 * A brand's money statement on the wire (EG-610): the JSON page the cabinet
 * lists, and the CSV it downloads, through the app's real security chain.
 *
 * The CSV is asked for the way the client asks for everything — with
 * `Accept: application/json` from its shared Dio — so a mapping that insisted
 * on `text/csv` in the request would answer the cabinet's button with a 406.
 */
@SpringJUnitWebConfig(WebSecurityTestContext::class, SponsorBrandControllerTest.Beans::class)
class SponsorBrandControllerTest {
    @Configuration
    @Import(SponsorBrandController::class)
    class Beans {
        @Bean
        fun sponsorService(): SponsorService = mock(SponsorService::class.java)

        @Bean
        fun sponsorQueryService(): SponsorQueryService = mock(SponsorQueryService::class.java)

        @Bean
        fun sponsorCampaignService(): SponsorCampaignService = mock(SponsorCampaignService::class.java)

        @Bean
        fun missionService(): MissionService = mock(MissionService::class.java)

        @Bean
        fun missionCatalog() = MissionCatalog(SponsorProperties())

        @Bean
        fun sponsorQuizService(): SponsorQuizService = mock(SponsorQuizService::class.java)

        @Bean
        fun sponsorConsentService(): SponsorConsentService = mock(SponsorConsentService::class.java)

        @Bean
        fun sponsorLogoService(): SponsorLogoService = mock(SponsorLogoService::class.java)

        @Bean
        fun sponsorStatementService(): SponsorStatementService = mock(SponsorStatementService::class.java)

        @Bean
        fun sponsorCampaignEventService(): SponsorCampaignEventService = mock(SponsorCampaignEventService::class.java)

        @Bean
        fun userService(): UserService = mock(UserService::class.java)
    }

    @Autowired
    private lateinit var context: WebApplicationContext

    @Autowired
    private lateinit var statementService: SponsorStatementService

    @Autowired
    private lateinit var campaignEventService: SponsorCampaignEventService

    @Autowired
    private lateinit var consentService: SponsorConsentService

    @Autowired
    private lateinit var userService: UserService

    @Autowired
    private lateinit var missionService: MissionService

    private lateinit var mvc: MockMvc

    private val wire = JacksonMapper().mapper()

    /** Mockito's matchers are declared platform-nullable; Kotlin needs telling. */
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        reset(statementService, campaignEventService, consentService, userService, missionService)
        given(userService.getAuthenticatedUser(nn(any()))).willReturn(CALLER)
        mvc = securedMvc(context)
    }

    @Test
    fun `the statement page carries its rows and its cursor under the contract's names, the time as a bare integer`() {
        given(statementService.statement(SLUG, CALLER_ID, 12L, "1792152000000000:4321", 20))
            .willReturn(
                SponsorStatementPageDto(
                    items = listOf(boostRow),
                    size = 20,
                    hasMore = true,
                    nextCursor = "1792152000000000:77",
                ),
            )

        val body =
            mvc
                .perform(
                    get("/brands/$SLUG/statement")
                        .param("campaignId", "12")
                        .param("after", "1792152000000000:4321")
                        .param("size", "20")
                        .accept(MediaType.APPLICATION_JSON)
                        .signedInAs("USER"),
                ).andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        val page = wire.readTree(body)
        val row = page["items"].single()

        assertThat(page.fieldNames().asSequence().toSet())
            .containsExactlyInAnyOrder("items", "size", "hasMore", "nextCursor")
        assertThat(page["size"].asInt()).isEqualTo(20)
        assertThat(page["hasMore"].asBoolean()).isTrue()
        assertThat(page["nextCursor"].asText()).isEqualTo("1792152000000000:77")
        assertThat(row.fieldNames().asSequence().toSet())
            .containsExactlyInAnyOrder(
                "id",
                "at",
                "kind",
                "amount",
                "campaignId",
                "campaignName",
                "tournamentId",
                "tournamentName",
                "payer",
                "mixed",
            )
        assertThat(row["id"].asLong()).isEqualTo(77L)
        assertThat(row["at"].isIntegralNumber).isTrue()
        assertThat(row["at"].asLong()).isEqualTo(AT)
        assertThat(row["kind"].asText()).isEqualTo("BOOST_PAID")
        assertThat(row["amount"].decimalValue()).isEqualByComparingTo("-70.00")
        assertThat(row["campaignId"].asLong()).isEqualTo(12L)
        assertThat(row["tournamentId"].asText()).isEqualTo("t1")
        assertThat(row["payer"].asText()).isEqualTo("nordwingpay")
        assertThat(row["mixed"].asBoolean()).isTrue()
    }

    @Test
    fun `with nothing asked, the statement is the whole brand's first page of fifty`() {
        given(statementService.statement(SLUG, CALLER_ID, null, null, 50))
            .willReturn(SponsorStatementPageDto(items = emptyList(), size = 50, hasMore = false, nextCursor = null))

        val body =
            mvc
                .perform(get("/brands/$SLUG/statement").accept(MediaType.APPLICATION_JSON).signedInAs("USER"))
                .andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        assertThat(wire.readTree(body)["size"].asInt()).isEqualTo(50)
    }

    @Test
    fun `the CSV is a UTF-8 text-csv attachment named for the brand and campaign, with the contract's header and quoted text`() {
        given(statementService.export(SLUG, CALLER_ID, 12L))
            .willReturn(SponsorStatementExport(listOf(campaignRow, boostRow), truncatedAt = null))

        val response =
            mvc
                .perform(
                    get("/brands/$SLUG/statement.csv")
                        .param("campaignId", "12")
                        .accept(MediaType.APPLICATION_JSON)
                        .signedInAs("USER"),
                ).andExpect(status().isOk)
                .andReturn()
                .response

        assertThat(MediaType.parseMediaType(response.contentType!!))
            .isEqualTo(MediaType.parseMediaType("text/csv;charset=UTF-8"))
        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
            .isEqualTo("attachment; filename=\"$SLUG-statement-12.csv\"")
        assertThat(response.getHeader(ResponseHeaders.STATEMENT_TRUNCATED)).isEqualTo("false")
        assertThat(response.getContentAsString(Charsets.UTF_8).split("\r\n"))
            .containsExactly(
                "\uFEFFat,kind,amount,currency,campaign_id,campaign,tournament_id,tournament,payer,mixed",
                "2026-10-16T12:00:00Z,CAMPAIGN_RESERVED,-60.00,USD,12,\"Spring, Summer cup\",,,\"nordwingpay\",false",
                "2026-10-16T12:00:00Z,BOOST_PAID,-70.00,USD,12,\"Spring, Summer cup\",t1,\"The \"\"Big\"\" Open\",\"nordwingpay\",true",
                "",
            )
    }

    @Test
    fun `the whole brand's CSV is named for the brand alone`() {
        given(statementService.export(SLUG, CALLER_ID, null)).willReturn(SponsorStatementExport(emptyList(), truncatedAt = null))

        val response =
            mvc
                .perform(get("/brands/$SLUG/statement.csv").signedInAs("USER"))
                .andExpect(status().isOk)
                .andReturn()
                .response

        assertThat(response.getHeader(HttpHeaders.CONTENT_DISPOSITION))
            .isEqualTo("attachment; filename=\"$SLUG-statement.csv\"")
        assertThat(response.getContentAsString(Charsets.UTF_8))
            .isEqualTo("\uFEFFat,kind,amount,currency,campaign_id,campaign,tournament_id,tournament,payer,mixed\r\n")
    }

    @Test
    fun `a signed-out visitor is asked to sign in and the statement is never read`() {
        mvc.perform(get("/brands/$SLUG/statement")).andExpect(status().isUnauthorized)
        mvc.perform(get("/brands/$SLUG/statement.csv")).andExpect(status().isUnauthorized)

        verifyNoInteractions(statementService)
    }

    @Test
    fun `the events on offer reach the wire as a row and the reason it is blocked, the start as a bare integer`() {
        given(campaignEventService.available(SLUG, CALLER_ID, 12L))
            .willReturn(listOf(SponsorAvailableEventDto(event("y0uth"), "YOUTH_CATEGORY"), SponsorAvailableEventDto(event("0pen"), null)))

        val body =
            mvc
                .perform(
                    get("/brands/$SLUG/events/available")
                        .param("campaignId", "12")
                        .accept(MediaType.APPLICATION_JSON)
                        .signedInAs("USER"),
                ).andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        val rows = wire.readTree(body).toList()

        assertThat(rows.map { it["tournament"]["id"].asText() }).containsExactly("y0uth", "0pen")
        assertThat(rows[0]["blockedReason"].asText()).isEqualTo("YOUTH_CATEGORY")
        assertThat(rows[1]["blockedReason"]?.isNull ?: true).isTrue()
        assertThat(rows[0]["tournament"]["startsAt"].isIntegralNumber).isTrue()
        assertThat(rows[0]["tournament"]["startsAt"].asLong()).isEqualTo(AT)
    }

    @Test
    fun `the events picked are posted as ids and the campaign comes back with them`() {
        given(campaignEventService.attach(SLUG, CALLER_ID, 12L, listOf("a1", "b2"))).willReturn(campaign)

        val body =
            mvc
                .perform(
                    post("/brands/$SLUG/campaigns/12/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""{"tournamentIds":["a1","b2"]}""")
                        .accept(MediaType.APPLICATION_JSON)
                        .signedInAs("USER"),
                ).andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        assertThat(wire.readTree(body)["id"].asLong()).isEqualTo(12L)
    }

    @Test
    fun `no events, or more than fifty, are refused before anything is asked`() {
        val tooMany = (1..51).joinToString(",") { "\"t$it\"" }

        listOf("[]", "[$tooMany]").forEach { ids ->
            mvc
                .perform(
                    post("/brands/$SLUG/campaigns/12/events")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""{"tournamentIds":$ids}""")
                        .signedInAs("USER"),
                ).andExpect(status().isBadRequest)
        }

        verifyNoInteractions(campaignEventService)
    }

    @Test
    fun `fifty events are not too many`() {
        val fifty = (1..50).map { "t$it" }

        given(campaignEventService.attach(SLUG, CALLER_ID, 12L, fifty)).willReturn(campaign)

        mvc
            .perform(
                post("/brands/$SLUG/campaigns/12/events")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"tournamentIds":[${fifty.joinToString(",") { "\"$it\"" }}]}""")
                    .signedInAs("USER"),
            ).andExpect(status().isOk)
    }

    @Test
    fun `an event is taken out by its id and the campaign comes back without it`() {
        given(campaignEventService.detach(SLUG, CALLER_ID, 12L, "a1")).willReturn(campaign)

        val body =
            mvc
                .perform(delete("/brands/$SLUG/campaigns/12/events/a1").accept(MediaType.APPLICATION_JSON).signedInAs("USER"))
                .andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        assertThat(wire.readTree(body)["id"].asLong()).isEqualTo(12L)
    }

    @Test
    fun `a signed-out visitor is asked to sign in and the events are never touched`() {
        mvc.perform(get("/brands/$SLUG/events/available").param("campaignId", "12")).andExpect(status().isUnauthorized)
        mvc
            .perform(
                post("/brands/$SLUG/campaigns/12/events")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"tournamentIds":["a1"]}"""),
            ).andExpect(status().isUnauthorized)
        mvc.perform(delete("/brands/$SLUG/campaigns/12/events/a1")).andExpect(status().isUnauthorized)

        verifyNoInteractions(campaignEventService)
    }

    @Test
    fun `the brand's consent list names each person and the campaign they agreed through`() {
        // EG-604: a brand that may name a winner has to know whom.
        given(consentService.forBrand(SLUG, CALLER_ID)).willReturn(
            listOf(
                SponsorConsentDto(
                    id = 41L,
                    sponsorSlug = SLUG,
                    sponsorName = "Nordwing Aviation",
                    purpose = "WINNER_BADGE",
                    shares = "nickname,avatar,placing",
                    text = "You agree that Nordwing Aviation may show …",
                    textVersion = "2026-10-16",
                    grantedAt = AT,
                    nickname = "a.holm",
                    campaignId = 12L,
                ),
            ),
        )

        val body =
            mvc
                .perform(get("/brands/$SLUG/consents").accept(MediaType.APPLICATION_JSON).signedInAs("USER"))
                .andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        val row = wire.readTree(body).single()

        assertThat(row["nickname"].asText()).isEqualTo("a.holm")
        assertThat(row["campaignId"].asLong()).isEqualTo(12L)
        assertThat(row["grantedAt"].isIntegralNumber).isTrue()
    }

    @Test
    fun `a code mission is bought with a zero reward and budget, as the cabinet sends them`() {
        // EG-615: the pool of codes is a code mission's ceiling, so the dialog
        // sends 0 for both, and the wire refused that before the service, the
        // one that knows the template, was ever asked.
        given(missionService.create(nn(eq(SLUG)), eq(CALLER_ID), eq(12L), nn(any()))).willReturn(quizMission)

        val body =
            mvc
                .perform(
                    post("/brands/$SLUG/campaigns/12/missions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""{"template":"BRAND_QUIZ","rewardAmount":0.0,"totalBudget":0.0,"promoCodes":["NW-1","NW-2"]}""")
                        .accept(MediaType.APPLICATION_JSON)
                        .signedInAs("USER"),
                ).andExpect(status().isOk)
                .andReturn()
                .response.contentAsString

        assertThat(wire.readTree(body)["id"].asLong()).isEqualTo(31L)

        val sent = missionAsked()

        assertThat(sent.template).isEqualTo("BRAND_QUIZ")
        assertThat(sent.rewardAmount).isEqualByComparingTo("0")
        assertThat(sent.totalBudget).isEqualByComparingTo("0")
        assertThat(sent.promoCodes).containsExactly("NW-1", "NW-2")
    }

    @Test
    fun `a code mission may leave the reward and budget out altogether`() {
        given(missionService.create(nn(eq(SLUG)), eq(CALLER_ID), eq(12L), nn(any()))).willReturn(quizMission)

        mvc
            .perform(
                post("/brands/$SLUG/campaigns/12/missions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"template":"BRAND_QUIZ","promoCodes":["NW-1"]}""")
                    .signedInAs("USER"),
            ).andExpect(status().isOk)

        assertThat(missionAsked().totalBudget).isEqualByComparingTo("0")
    }

    @Test
    fun `a money mission's zero is no longer refused on the wire but by the service, which reads the template`() {
        // The floor of 0.01 now depends on the template; MissionServiceTest
        // proves the service's refusal itself.
        given(missionService.create(nn(eq(SLUG)), eq(CALLER_ID), eq(12L), nn(any())))
            .willThrow(ApiException(HttpStatus.BAD_REQUEST, "A money mission's reward and budget must each be at least 0.01"))

        mvc
            .perform(
                post("/brands/$SLUG/campaigns/12/missions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"template":"SOLVE_PUZZLE","rewardAmount":0,"totalBudget":0}""")
                    .signedInAs("USER"),
            ).andExpect(status().isBadRequest)
            .andExpect(status().reason("A money mission's reward and budget must each be at least 0.01"))

        assertThat(missionAsked().template).isEqualTo("SOLVE_PUZZLE")
    }

    @Test
    fun `a negative reward or budget is still refused before the service is asked`() {
        listOf(
            """{"template":"BRAND_QUIZ","rewardAmount":-1,"totalBudget":0,"promoCodes":["NW-1"]}""",
            """{"template":"SOLVE_PUZZLE","rewardAmount":2,"totalBudget":-5}""",
        ).forEach { json ->
            mvc
                .perform(
                    post("/brands/$SLUG/campaigns/12/missions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json)
                        .signedInAs("USER"),
                ).andExpect(status().isBadRequest)
        }

        verifyNoInteractions(missionService)
    }

    /** The one mission purchase the controller handed the service. */
    private fun missionAsked(): SponsorMissionCreateDto {
        val sent = ArgumentCaptor.forClass(SponsorMissionCreateDto::class.java)

        verify(missionService).create(nn(eq(SLUG)), eq(CALLER_ID), eq(12L), nn(sent.capture()))

        return sent.value
    }

    private fun event(id: String) =
        SponsorTournamentRowDto(
            id = id,
            name = "Friday Night Blitz",
            slug = "fnb$id",
            speed = "BLITZ",
            timeBaseMs = 180_000,
            timeIncrementMs = 0,
            startsAt = AT,
            endsAt = AT + 3_600_000,
            status = "SCHEDULED",
            youth = id == "y0uth",
            eventClass = if (id == "y0uth") EventClass.YOUTH else EventClass.RATED,
            players = 0,
            pool = BigDecimal.ZERO,
            sponsorBoost = BigDecimal.ZERO,
            winnerNickname = null,
            winnerAvatarUrl = null,
        )

    private companion object {
        const val SLUG = "nordwing-aviation"
        const val CALLER_ID = 7L

        /** 2026-10-16T12:00:00Z. */
        const val AT = 1_792_152_000_000L

        val campaign =
            SponsorCampaignDto(
                id = 12L,
                name = "Spring arenas",
                status = "DRAFT",
                prizeBoostBudget = BigDecimal("1000.00"),
                committedBoost = BigDecimal.ZERO,
                spentBoost = BigDecimal.ZERO,
                refundedBoost = BigDecimal.ZERO,
                remainingBudget = BigDecimal("1000.00"),
                feeAmount = BigDecimal("100.00"),
                editable = true,
            )

        val quizMission =
            SponsorMissionDto(
                id = 31L,
                template = "BRAND_QUIZ",
                category = "BRAND",
                integrity = "OFF_BOARD",
                status = "DRAFT",
                rewardType = "PROMO_CODE",
                rewardAmount = BigDecimal.ZERO,
                threshold = 1,
                capPerPlayer = 1,
                totalBudget = BigDecimal.ZERO,
                paid = BigDecimal.ZERO,
                committed = BigDecimal.ZERO,
                refunded = BigDecimal.ZERO,
                minReputation = 60,
                minAccountAgeDays = 7,
                requiresJoinedEvent = false,
                claimsReached = 0,
                claimsPaid = 0,
                quizStatus = "DRAFT",
            )

        val CALLER = User(id = CALLER_ID, email = "pay@example.com", nickname = "nordwingpay", roles = listOf(UserRole.USER))

        val campaignRow =
            SponsorStatementRowDto(
                at = AT,
                id = 76L,
                kind = "CAMPAIGN_RESERVED",
                amount = BigDecimal("-60.00"),
                campaignId = 12L,
                campaignName = "Spring, Summer cup",
                tournamentId = null,
                tournamentName = null,
                payer = "nordwingpay",
                mixed = false,
            )

        val boostRow =
            SponsorStatementRowDto(
                at = AT,
                id = 77L,
                kind = "BOOST_PAID",
                amount = BigDecimal("-70.00"),
                campaignId = 12L,
                campaignName = "Spring, Summer cup",
                tournamentId = "t1",
                tournamentName = "The \"Big\" Open",
                payer = "nordwingpay",
                mixed = true,
            )
    }
}
