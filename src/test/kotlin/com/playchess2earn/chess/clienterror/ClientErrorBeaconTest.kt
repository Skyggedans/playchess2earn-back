package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.security.WebSecurityTestContext
import com.playchess2earn.chess.shared.security.securedMvc
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.reset
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.context.WebApplicationContext

/**
 * The reload path: a page being torn down cannot wait for an XHR, so the
 * client hands the batch to `navigator.sendBeacon`.
 *
 * A beacon with a JSON body would be a preflighted request, and a page that is
 * already unloading cannot answer a preflight — so it goes out as `text/plain`
 * and the server parses the same JSON by hand. This is the whole reason the
 * second content type exists; without it the reports of exactly the players
 * whose page broke badly enough to reload are the ones that never arrive.
 */
@SpringJUnitWebConfig(WebSecurityTestContext::class, ClientErrorBeaconTest.Beans::class)
class ClientErrorBeaconTest {
    @Configuration
    @Import(ClientErrorController::class)
    class Beans {
        @Bean
        fun clientErrorService(): ClientErrorService = mock(ClientErrorService::class.java)

        /** The app's own mapper and the real bean validator — the parser is the thing under test. */
        @Bean
        fun beaconParser(): ClientErrorBeaconParser =
            ClientErrorBeaconParser(
                JacksonMapper().mapper(),
                LocalValidatorFactoryBean().apply { afterPropertiesSet() },
            )
    }

    @Autowired
    private lateinit var context: WebApplicationContext

    @Autowired
    private lateinit var service: ClientErrorService

    private lateinit var mvc: MockMvc

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        reset(service)
        mvc = securedMvc(context)
    }

    @Test
    fun `a beacon sent as plain text is read as the same batch`() {
        mvc
            .perform(
                post("/client-errors")
                    .contentType("text/plain;charset=UTF-8")
                    .content(
                        """
                        {"reports":[{"kind":"BOOT","message":"main.dart.js 404","source":"index.html",
                        "fingerprint":"deadbeef"}],"buildId":"dev","platform":"web"}
                        """.trimIndent(),
                    ),
            ).andExpect(status().isNoContent)

        val captor = ArgumentCaptor.forClass(com.playchess2earn.chess.clienterror.dto.ClientErrorBatchDto::class.java)

        verify(service).record(nn(captor.capture()), nn(any()))

        val batch = captor.value

        assertThat(batch.buildId).isEqualTo("dev")
        assertThat(batch.platform).isEqualTo("web")
        assertThat(batch.reports.single().kind).isEqualTo("BOOT")
        assertThat(batch.reports.single().source).isEqualTo("index.html")
    }

    @Test
    fun `a beacon the server cannot parse is dropped rather than answered`() {
        // Nobody is left to read a 400: the page that sent this is gone. The
        // batch is dropped and the endpoint keeps its promise to always 204.
        mvc
            .perform(
                post("/client-errors")
                    .contentType("text/plain;charset=UTF-8")
                    .content("not json at all"),
            ).andExpect(status().isNoContent)

        verifyNoInteractions(service)
    }

    @Test
    fun `a beacon whose batch breaks the contract is dropped, not stored`() {
        // The same caps the JSON path enforces with `@Valid`: twenty reports,
        // a kind, a message. A hand-parsed body must not be the way around them.
        mvc
            .perform(
                post("/client-errors")
                    .contentType("text/plain;charset=UTF-8")
                    .content("""{"reports":[{"kind":"","message":""}]}"""),
            ).andExpect(status().isNoContent)

        verifyNoInteractions(service)
    }

    @Test
    fun `the JSON path still answers as it did`() {
        mvc
            .perform(
                post("/client-errors")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """{"reports":[{"kind":"FLUTTER","message":"boom","fingerprint":"deadbeef"}],"platform":"web"}""",
                    ),
            ).andExpect(status().isNoContent)

        verify(service).record(nn(any()), nn(any()))
    }

    @Test
    fun `a beacon is anonymous and still accepted`() {
        // sendBeacon carries no Authorization header, so the batch arrives
        // without a principal; the endpoint is permitAll for this reason.
        mvc
            .perform(
                post("/client-errors")
                    .contentType("text/plain;charset=UTF-8")
                    .content("""{"reports":[{"kind":"BOOT","message":"canvaskit failed"}],"platform":"web"}"""),
            ).andExpect(status().isNoContent)

        val captor = ArgumentCaptor.forClass(ReportContext::class.java)

        verify(service).record(nn(any()), nn(captor.capture()))

        assertThat(captor.value.userId).isNull()
    }
}
