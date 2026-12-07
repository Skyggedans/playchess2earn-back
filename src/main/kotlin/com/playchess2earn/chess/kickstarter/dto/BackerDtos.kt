package com.playchess2earn.chess.kickstarter.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.kickstarter.Backer
import com.playchess2earn.chess.kickstarter.BackerBadgeTier
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size

/** A backer badge: what it says and the icon key the client draws (EG-877). */
data class BackerBadgeDto(
    @param:JsonProperty("label")
    val label: String,
    @param:JsonProperty("icon")
    val icon: String,
    @param:JsonProperty("tier")
    val tier: String,
)

data class BackerImportResultDto(
    @param:JsonProperty("rows")
    val rows: Int,
    @param:JsonProperty("created")
    val created: Int,
    @param:JsonProperty("updated")
    val updated: Int,
)

/** One name on the public wall. Deliberately no email, no amount. */
data class BackerWallEntryDto(
    @param:JsonProperty("name")
    val name: String,
    @param:JsonProperty("badgeLabel")
    val badgeLabel: String,
    @param:JsonProperty("badgeIcon")
    val badgeIcon: String,
    @param:JsonProperty("profileNickname")
    val profileNickname: String?,
)

data class BackerWallDto(
    @param:JsonProperty("entries")
    val entries: List<BackerWallEntryDto>,
    @param:JsonProperty("total")
    val total: Int,
    @param:JsonProperty("page")
    val page: Int,
    @param:JsonProperty("pageSize")
    val pageSize: Int,
)

/** The signed-in account's own backer status. */
data class MyBackerDto(
    @param:JsonProperty("isLinked")
    val isLinked: Boolean,
    @param:JsonProperty("isActive")
    val isActive: Boolean,
    @param:JsonProperty("tier")
    val tier: String?,
    @param:JsonProperty("badge")
    val badge: BackerBadgeDto?,
    @param:JsonProperty("showPublicly")
    val showPublicly: Boolean,
    @param:JsonProperty("publicName")
    val publicName: String?,
)

data class BackerLinkRequestDto(
    @param:JsonProperty("email")
    @field:NotBlank(message = "required")
    @field:Email(message = "email")
    @field:Size(max = 254, message = "length")
    val email: String,
)

data class BackerLinkConfirmDto(
    @param:JsonProperty("code")
    @field:Pattern(regexp = "^\\s*\\d{6}\\s*$", message = "code")
    val code: String,
)

data class BackerWallSettingsDto(
    @param:JsonProperty("showPublicly")
    val showPublicly: Boolean,
    @param:JsonProperty("publicName")
    @field:Size(max = 60, message = "length")
    val publicName: String? = null,
)

/** A backer as the admin sees it, email and amount included. */
data class AdminBackerDto(
    @param:JsonProperty("email")
    val email: String,
    @param:JsonProperty("name")
    val name: String,
    @param:JsonProperty("tier")
    val tier: String,
    @param:JsonProperty("amountCents")
    val amountCents: Long,
    @param:JsonProperty("pledgeStatus")
    val pledgeStatus: String,
    @param:JsonProperty("isActive")
    val isActive: Boolean,
    @param:JsonProperty("linkedUserId")
    val linkedUserId: Long?,
    @param:JsonProperty("showPublicly")
    val showPublicly: Boolean,
)

fun Backer.toAdminDto(): AdminBackerDto =
    AdminBackerDto(email, name, tier, amountCents, pledgeStatus, isActive, linkedUserId, showPublicly)

data class BadgeTierDto(
    @param:JsonProperty("tier")
    @field:NotBlank(message = "required")
    @field:Size(max = 120, message = "length")
    val tier: String,
    @param:JsonProperty("label")
    @field:NotBlank(message = "required")
    @field:Size(max = 60, message = "length")
    val label: String,
    @param:JsonProperty("icon")
    @field:NotBlank(message = "required")
    @field:Size(max = 32, message = "length")
    val icon: String,
    @param:JsonProperty("rank")
    @field:Positive
    val rank: Int,
)

data class BadgeTiersDto(
    @param:JsonProperty("tiers")
    @field:Size(max = 50, message = "length")
    @field:Valid
    val tiers: List<BadgeTierDto>,
)

fun BackerBadgeTier.toDto(): BadgeTierDto = BadgeTierDto(tier, label, icon, rank)
