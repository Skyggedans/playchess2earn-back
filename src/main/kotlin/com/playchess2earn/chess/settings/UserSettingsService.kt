package com.playchess2earn.chess.settings

import com.playchess2earn.chess.settings.dto.ChannelPrefsDto
import com.playchess2earn.chess.settings.dto.NotificationPrefsDto
import com.playchess2earn.chess.settings.dto.UserSettingsDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UserSettingsService(
    private val userSettingsRepository: UserSettingsRepository,
    private val userService: UserService,
) {
    @Transactional
    fun getForCurrentUser(authentication: Authentication): UserSettingsDto = settingsFor(authentication).toDto()

    /**
     * Full replace: the client autosaves the whole settings object on every
     * change, so no per-field patching is needed.
     */
    @Transactional
    fun update(
        authentication: Authentication,
        dto: UserSettingsDto,
    ): UserSettingsDto {
        val existing = settingsFor(authentication)

        return userSettingsRepository
            .save(dto.toEntity(id = existing.id, userId = existing.userId))
            .toDto()
    }

    /**
     * Persist just the onboarding "Fair play" recording defaults for the current
     * user, creating the settings row with defaults first if needed. Called by the
     * onboarding module's /complete step.
     */
    @Transactional
    fun updateRecordingDefaults(
        authentication: Authentication,
        camera: Boolean,
        screen: Boolean,
    ) {
        val settings = settingsFor(authentication)

        userSettingsRepository.updateRecordingDefaults(settings.userId, camera, screen)
    }

    private fun settingsFor(authentication: Authentication): UserSettings {
        val user = userService.getAuthenticatedUser(authentication)

        val userId =
            user.id
                ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        return userSettingsRepository.findByUserId(userId)
            ?: userSettingsRepository.save(UserSettings(userId = userId))
    }
}

private fun UserSettings.toDto(): UserSettingsDto =
    UserSettingsDto(
        premove = premove,
        autoQueen = autoQueen,
        confirmResign = confirmResign,
        moveSounds = moveSounds,
        recordCameraDefault = recordCameraDefault,
        recordScreenDefault = recordScreenDefault,
        pieceSet = pieceSet,
        boardTheme = boardTheme,
        challengePolicy = challengePolicy,
        messagePolicy = messagePolicy,
        onlineVisibility = onlineVisibility,
        showRatings = showRatings,
        notifications =
            NotificationPrefsDto(
                yourMove = ChannelPrefsDto(notifyYourMovePush, notifyYourMoveEmail),
                friendChallenges = ChannelPrefsDto(notifyFriendChallengesPush, notifyFriendChallengesEmail),
                friendsSocial = ChannelPrefsDto(notifyFriendsSocialPush, notifyFriendsSocialEmail),
                tournamentStarting = ChannelPrefsDto(notifyTournamentStartingPush, notifyTournamentStartingEmail),
                pairings = ChannelPrefsDto(notifyPairingsPush, notifyPairingsEmail),
                stakeSettled = ChannelPrefsDto(notifyStakeSettledPush, notifyStakeSettledEmail),
                depositsWithdrawals = ChannelPrefsDto(notifyDepositsWithdrawalsPush, notifyDepositsWithdrawalsEmail),
                tribunal = ChannelPrefsDto(notifyTribunalPush, notifyTribunalEmail),
            ),
        weeklyDigest = weeklyDigest,
        showToSpectators = showToSpectators,
        showInPromoWinners = showInPromoWinners,
    )

private fun UserSettingsDto.toEntity(
    id: Long?,
    userId: Long,
): UserSettings =
    UserSettings(
        id = id,
        userId = userId,
        premove = premove,
        autoQueen = autoQueen,
        confirmResign = confirmResign,
        moveSounds = moveSounds,
        recordCameraDefault = recordCameraDefault,
        recordScreenDefault = recordScreenDefault,
        pieceSet = pieceSet,
        boardTheme = boardTheme,
        challengePolicy = challengePolicy,
        messagePolicy = messagePolicy,
        onlineVisibility = onlineVisibility,
        showRatings = showRatings,
        notifyYourMovePush = notifications.yourMove.push,
        notifyYourMoveEmail = notifications.yourMove.email,
        notifyFriendChallengesPush = notifications.friendChallenges.push,
        notifyFriendChallengesEmail = notifications.friendChallenges.email,
        notifyFriendsSocialPush = notifications.friendsSocial.push,
        notifyFriendsSocialEmail = notifications.friendsSocial.email,
        notifyTournamentStartingPush = notifications.tournamentStarting.push,
        notifyTournamentStartingEmail = notifications.tournamentStarting.email,
        notifyPairingsPush = notifications.pairings.push,
        notifyPairingsEmail = notifications.pairings.email,
        notifyStakeSettledPush = notifications.stakeSettled.push,
        notifyStakeSettledEmail = notifications.stakeSettled.email,
        notifyDepositsWithdrawalsPush = notifications.depositsWithdrawals.push,
        notifyDepositsWithdrawalsEmail = notifications.depositsWithdrawals.email,
        notifyTribunalPush = notifications.tribunal.push,
        notifyTribunalEmail = notifications.tribunal.email,
        weeklyDigest = weeklyDigest,
        showToSpectators = showToSpectators,
        showInPromoWinners = showInPromoWinners,
    )
