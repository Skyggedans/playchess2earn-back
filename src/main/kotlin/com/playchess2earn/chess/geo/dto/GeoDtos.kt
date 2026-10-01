package com.playchess2earn.chess.geo.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.geo.GeoDecision
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size


@JsonInclude(JsonInclude.Include.NON_NULL)
data class GeoStatusDto(
    @param:JsonProperty("decision")
    val decision: GeoDecision,
    /** ISO alpha-2, or null when the address could not be placed. */
    @param:JsonProperty("countryCode")
    val countryCode: String? = null,
    /** English display name, so the wall can say where it thinks you are. */
    @param:JsonProperty("countryName")
    val countryName: String? = null,
    @param:JsonProperty("freePlayAvailable")
    val freePlayAvailable: Boolean,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class GeoJurisdictionsDto(
    @param:JsonProperty("allowed")
    val allowed: List<GeoCountryDto>,
    @param:JsonProperty("freePlayOnly")
    val freePlayOnly: List<GeoCountryDto>,
    @param:JsonProperty("blocked")
    val blocked: List<GeoCountryDto>,
    /** True in denylist mode: anything not listed is allowed. */
    @param:JsonProperty("openByDefault")
    val openByDefault: Boolean,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class GeoCountryDto(
    @param:JsonProperty("code")
    val code: String,
    @param:JsonProperty("name")
    val name: String,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class GeoNotifyDto(
    @param:JsonProperty("email")
    @field:NotEmpty(message = "required")
    @field:Email(message = "notEmail")
    // RFC 5321's limit; @Email alone lets 320 through (EG-500).
    @field:Size(max = 254, message = "length")
    val email: String,
)
