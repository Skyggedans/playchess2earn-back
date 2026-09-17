package com.playchess2earn.chess.clienterror.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.clienterror.ClientError
import com.playchess2earn.chess.clienterror.ClientErrorGroup
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * What the client POSTs: a small batch under one build id and platform.
 *
 * `ignoreUnknown` because the primary `ObjectMapper` is hand-built, so Boot's
 * lenient default does not apply and a key the Dart model gained before this
 * DTO did would turn the whole batch into a 400 — which the client swallows
 * by design, so nobody would learn of it. A diagnostics endpoint accepts a
 * superset.
 *
 * The `@Size` caps refuse an abusive payload with a 400 rather than storing a
 * truncated copy of it; the body-size filter in front is what keeps such a
 * payload from being read at all.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
data class ClientErrorBatchDto(
    @param:JsonProperty("reports")
    @field:Size(max = 20, message = "length")
    @field:Valid
    val reports: List<ClientErrorReportDto>,
    @param:JsonProperty("buildId")
    @field:Size(max = 64, message = "length")
    val buildId: String? = null,
    @param:JsonProperty("platform")
    @field:Size(max = 64, message = "length")
    val platform: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
data class ClientErrorReportDto(
    @param:JsonProperty("kind")
    @field:NotBlank(message = "required")
    @field:Size(max = 32, message = "length")
    val kind: String,
    @param:JsonProperty("message")
    @field:NotBlank(message = "required")
    @field:Size(max = 1000, message = "length")
    val message: String,
    @param:JsonProperty("errorType")
    @field:Size(max = 255, message = "length")
    val errorType: String? = null,
    @param:JsonProperty("stackTrace")
    @field:Size(max = 4000, message = "length")
    val stackTrace: String? = null,
    @param:JsonProperty("source")
    @field:Size(max = 255, message = "length")
    val source: String? = null,
    @param:JsonProperty("httpMethod")
    @field:Size(max = 16, message = "length")
    val httpMethod: String? = null,
    @param:JsonProperty("httpStatus")
    val httpStatus: Int? = null,
    @param:JsonProperty("route")
    @field:Size(max = 512, message = "length")
    val route: String? = null,
    @param:JsonProperty("fingerprint")
    @field:Size(max = 16, message = "length")
    val fingerprint: String? = null,
    /** Epoch millis; there is no JSR-310 module on the wire mapper. */
    @param:JsonProperty("occurredAt")
    val occurredAt: Long? = null,
)

/** One stored report, as the admin listing shows it. Timestamps are epoch millis. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ClientErrorDto(
    @param:JsonProperty("id")
    val id: Long?,
    @param:JsonProperty("kind")
    val kind: String,
    @param:JsonProperty("message")
    val message: String,
    @param:JsonProperty("errorType")
    val errorType: String?,
    @param:JsonProperty("stackTrace")
    val stackTrace: String?,
    @param:JsonProperty("fingerprint")
    val fingerprint: String,
    @param:JsonProperty("source")
    val source: String?,
    @param:JsonProperty("httpMethod")
    val httpMethod: String?,
    @param:JsonProperty("httpStatus")
    val httpStatus: Int?,
    @param:JsonProperty("route")
    val route: String?,
    @param:JsonProperty("userId")
    val userId: Long?,
    @param:JsonProperty("buildId")
    val buildId: String?,
    @param:JsonProperty("platform")
    val platform: String?,
    @param:JsonProperty("userAgent")
    val userAgent: String?,
    @param:JsonProperty("ipAddress")
    val ipAddress: String?,
    @param:JsonProperty("occurredAt")
    val occurredAt: Long?,
    @param:JsonProperty("createdAt")
    val createdAt: Long?,
)

/** A page of the admin listing. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ClientErrorPageDto(
    @param:JsonProperty("items")
    val items: List<ClientErrorDto>,
    @param:JsonProperty("total")
    val total: Long,
    @param:JsonProperty("page")
    val page: Int,
    @param:JsonProperty("size")
    val size: Int,
)

/** One group of the admin summary. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ClientErrorGroupDto(
    @param:JsonProperty("fingerprint")
    val fingerprint: String,
    @param:JsonProperty("kind")
    val kind: String,
    @param:JsonProperty("sampleMessage")
    val sampleMessage: String,
    @param:JsonProperty("count")
    val count: Long,
    @param:JsonProperty("lastSeenAt")
    val lastSeenAt: Long?,
)

fun ClientError.toDto() =
    ClientErrorDto(
        id = id,
        kind = kind,
        message = message,
        errorType = errorType,
        stackTrace = stackTrace,
        fingerprint = fingerprint,
        source = source,
        httpMethod = httpMethod,
        httpStatus = httpStatus,
        route = route,
        userId = userId,
        buildId = buildId,
        platform = platform,
        userAgent = userAgent,
        ipAddress = ipAddress,
        occurredAt = occurredAt?.time,
        createdAt = createdAt?.time,
    )

fun ClientErrorGroup.toDto() =
    ClientErrorGroupDto(
        fingerprint = fingerprint,
        kind = kind,
        sampleMessage = sampleMessage,
        count = count,
        lastSeenAt = lastSeenAt?.time,
    )
