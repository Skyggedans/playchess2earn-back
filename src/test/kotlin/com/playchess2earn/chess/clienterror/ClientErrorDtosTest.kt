package com.playchess2earn.chess.clienterror

import com.fasterxml.jackson.databind.exc.MismatchedInputException
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.clienterror.dto.ClientErrorBatchDto
import com.playchess2earn.chess.clienterror.dto.ClientErrorReportDto
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The wire shape, through the same strict mapper the app hand-builds.
 *
 * Boot's lenient "ignore unknown" default does not apply to a `@Primary`
 * mapper somebody wrote by hand, so this is where a key the Dart model gained
 * first would otherwise turn into a 400 the client swallows without a word.
 */
class ClientErrorDtosTest {
    private val mapper = jacksonObjectMapper()
    private val validator = Validation.buildDefaultValidatorFactory().validator

    private val sample =
        """
        {
          "reports": [
            {
              "kind": "NETWORK",
              "message": "DioException [connection error]",
              "errorType": "connectionError",
              "stackTrace": "#0 main",
              "source": "GET /players",
              "httpMethod": "GET",
              "httpStatus": 503,
              "route": "/players",
              "fingerprint": "cafebabe",
              "occurredAt": 1700000000000,
              "somethingNewer": true
            }
          ],
          "buildId": "abc123",
          "platform": "web",
          "schemaVersion": 2
        }
        """.trimIndent()

    @Test
    fun `a batch with keys this DTO does not know still parses`() {
        val batch = mapper.readValue<ClientErrorBatchDto>(sample)

        assertThat(batch.buildId).isEqualTo("abc123")
        assertThat(batch.platform).isEqualTo("web")

        val report = batch.reports.single()

        assertThat(report.kind).isEqualTo("NETWORK")
        assertThat(report.message).isEqualTo("DioException [connection error]")
        assertThat(report.httpStatus).isEqualTo(503)
        assertThat(report.fingerprint).isEqualTo("cafebabe")
        assertThat(report.occurredAt).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a report without a kind does not parse`() {
        val json = """{"reports":[{"message":"boom"}]}"""

        assertThatThrownBy { mapper.readValue<ClientErrorBatchDto>(json) }
            .isInstanceOf(MismatchedInputException::class.java)
    }

    @Test
    fun `the optional fields may simply be absent`() {
        val batch = mapper.readValue<ClientErrorBatchDto>("""{"reports":[{"kind":"FLUTTER","message":"boom"}]}""")

        assertThat(batch.buildId).isNull()
        assertThat(batch.reports.single().fingerprint).isNull()
        assertThat(validator.validate(batch)).isEmpty()
    }

    @Test
    fun `an oversize field is refused by validation, not truncated`() {
        // Cascades into the list: the constraint is on the element, and
        // `@Valid` on the list is what makes it reach there.
        val batch =
            mapper.readValue<ClientErrorBatchDto>(
                """{"reports":[{"kind":"FLUTTER","message":"${"m".repeat(1001)}"}]}""",
            )

        val violations = validator.validate(batch)

        assertThat(violations.map { it.propertyPath.toString() }).containsExactly("reports[0].message")
    }

    @Test
    fun `a batch past twenty reports is refused`() {
        val reports = List(21) { """{"kind":"FLUTTER","message":"boom"}""" }.joinToString(",")
        val batch = mapper.readValue<ClientErrorBatchDto>("""{"reports":[$reports]}""")

        assertThat(validator.validate(batch).map { it.propertyPath.toString() }).containsExactly("reports")
    }

    @Test
    fun `the body cap admits a full batch of reports at every field's maximum`() {
        // The two ceilings have to agree: the client batches up to twenty
        // reports, so a cap the validator would wave through but the filter
        // would 413 is a batch lost twice over — refused, retried once, and
        // dropped — with nobody told. The stack is the realistic shape, one
        // frame per line, so its newlines are paid for as the escapes they
        // become on the wire.
        val stack = List(50) { "x".repeat(79) }.joinToString("\n")
        val report =
            ClientErrorReportDto(
                kind = "x".repeat(32),
                message = "x".repeat(1000),
                errorType = "x".repeat(255),
                stackTrace = stack,
                source = "x".repeat(255),
                httpMethod = "x".repeat(16),
                httpStatus = 503,
                route = "x".repeat(512),
                fingerprint = "x".repeat(16),
                occurredAt = 1_700_000_000_000,
            )
        val batch = ClientErrorBatchDto(reports = List(20) { report }, buildId = "x".repeat(64), platform = "x".repeat(64))

        assertThat(validator.validate(batch)).isEmpty()
        assertThat(mapper.writeValueAsBytes(batch).size).isLessThanOrEqualTo(ClientErrorProperties().maxBodyBytes)
    }
}
