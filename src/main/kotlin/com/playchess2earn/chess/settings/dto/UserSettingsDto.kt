package com.playchess2earn.chess.settings.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import jakarta.validation.constraints.Size

/** Push/email delivery switches for one notification category. */
data class ChannelPrefsDto(
    @param:JsonProperty("push")
    val push: Boolean,
    @param:JsonProperty("email")
    val email: Boolean,
)

data class NotificationPrefsDto(
    @param:JsonProperty("yourMove")
    val yourMove: ChannelPrefsDto,
    @param:JsonProperty("friendChallenges")
    val friendChallenges: ChannelPrefsDto,
    @param:JsonProperty("friendsSocial")
    val friendsSocial: ChannelPrefsDto,
    @param:JsonProperty("tournamentStarting")
    val tournamentStarting: ChannelPrefsDto,
    @param:JsonProperty("pairings")
    val pairings: ChannelPrefsDto,
    @param:JsonProperty("stakeSettled")
    val stakeSettled: ChannelPrefsDto,
    @param:JsonProperty("depositsWithdrawals")
    val depositsWithdrawals: ChannelPrefsDto,
    @param:JsonProperty("tribunal")
    val tribunal: ChannelPrefsDto,
)

data class UserSettingsDto(
    @param:JsonProperty("premove")
    val premove: Boolean,
    @param:JsonProperty("autoQueen")
    val autoQueen: Boolean,
    @param:JsonProperty("confirmResign")
    val confirmResign: Boolean,
    @param:JsonProperty("moveSounds")
    val moveSounds: Boolean,
    // Defaulted so a settings payload from an older client (pre-onboarding) still
    // deserializes; onboarding and the Settings UI send them explicitly.
    @param:JsonProperty("recordCameraDefault")
    val recordCameraDefault: Boolean = false,
    @param:JsonProperty("recordScreenDefault")
    val recordScreenDefault: Boolean = false,
    // Names the client picks from a list, held to their columns' width
    // (EG-500).
    @param:JsonProperty("pieceSet")
    @field:Size(max = 255, message = "length")
    val pieceSet: String,
    @param:JsonProperty("boardTheme")
    @field:Size(max = 255, message = "length")
    val boardTheme: String,
    @param:JsonProperty("challengePolicy")
    val challengePolicy: AudiencePolicy,
    @param:JsonProperty("messagePolicy")
    val messagePolicy: AudiencePolicy,
    @param:JsonProperty("onlineVisibility")
    val onlineVisibility: AudiencePolicy,
    @param:JsonProperty("showRatings")
    val showRatings: Boolean,
    @param:JsonProperty("notifications")
    val notifications: NotificationPrefsDto,
    @param:JsonProperty("weeklyDigest")
    val weeklyDigest: Boolean,
)
