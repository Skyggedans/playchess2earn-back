package com.playchess2earn.chess

import com.playchess2earn.chess.analysis.AnalysisAutoProperties
import com.playchess2earn.chess.analysis.AnalysisCreditProperties
import com.playchess2earn.chess.analysis.AnalysisProperties
import com.playchess2earn.chess.analysis.AnthropicProperties
import com.playchess2earn.chess.analysis.CoachProperties
import com.playchess2earn.chess.analysis.GeminiProperties
import com.playchess2earn.chess.backfill.BackfillProperties
import com.playchess2earn.chess.bot.BotProperties
import com.playchess2earn.chess.chat.ChatLimitsProperties
import com.playchess2earn.chess.clienterror.ClientErrorProperties
import com.playchess2earn.chess.collusion.CollusionProperties
import com.playchess2earn.chess.crypto.CryptoProperties
import com.playchess2earn.chess.digest.WeeklyDigestProperties
import com.playchess2earn.chess.email.MailProperties
import com.playchess2earn.chess.fairplay.FairPlayProperties
import com.playchess2earn.chess.game.GameCaptureProperties
import com.playchess2earn.chess.game.GameDisconnectProperties
import com.playchess2earn.chess.game.GameFirstMoveProperties
import com.playchess2earn.chess.game.GameLimitsProperties
import com.playchess2earn.chess.game.GameTimeoutProperties
import com.playchess2earn.chess.game.StaleGameProperties
import com.playchess2earn.chess.livekit.LiveKitProperties
import com.playchess2earn.chess.lobby.LobbyLimitsProperties
import com.playchess2earn.chess.lobby.LobbyStaleProperties
import com.playchess2earn.chess.lobby.MatchmakingProperties
import com.playchess2earn.chess.lobby.RecordingProperties
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.onboarding.ChessComProperties
import com.playchess2earn.chess.onboarding.LichessProperties
import com.playchess2earn.chess.presence.PresenceProperties
import com.playchess2earn.chess.puzzle.PuzzleProperties
import com.playchess2earn.chess.referral.ReferralProperties
import com.playchess2earn.chess.responsible.ResponsibleProperties
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.event.EventResubmissionProperties
import com.playchess2earn.chess.shared.maintenance.MaintenanceProperties
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.storage.S3Properties
import com.playchess2earn.chess.shared.web.CorsProperties
import com.playchess2earn.chess.shared.web.StompRelayProperties
import com.playchess2earn.chess.sponsor.SponsorProperties
import com.playchess2earn.chess.user.AuthRateLimitProperties
import com.playchess2earn.chess.user.SignupProperties
import com.playchess2earn.chess.user.ServiceAccountsProperties
import com.playchess2earn.chess.telegramauth.TelegramAuthProperties
import com.playchess2earn.chess.tournament.PlatformArenaProperties
import com.playchess2earn.chess.tournament.TournamentProperties
import com.playchess2earn.chess.tribunal.TribunalAutoDetectProperties
import com.playchess2earn.chess.tribunal.TribunalModeratorProperties
import com.playchess2earn.chess.tribunal.TribunalProperties
import com.playchess2earn.chess.trophy.TrophyProperties
import com.playchess2earn.chess.walletauth.WalletAuthProperties
import com.playchess2earn.chess.shared.geo.GeoProperties
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.reputation.ReputationGatingProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity

// @EnableSpringDataWebSupport(pageSerializationMode = EnableSpringDataWebSupport.PageSerializationMode.VIA_DTO)
@EnableMethodSecurity
@SpringBootApplication
@EnableScheduling
@EnableAsync
@EnableConfigurationProperties(
    AnalysisAutoProperties::class,
    AnalysisCreditProperties::class,
    AnalysisProperties::class,
    AnthropicProperties::class,
    CoachProperties::class,
    AntiCheatProperties::class,
    AuthRateLimitProperties::class,
    SignupProperties::class,
    BackfillProperties::class,
    BotProperties::class,
    ChatLimitsProperties::class,
    ClientErrorProperties::class,
    CollusionProperties::class,
    CorsProperties::class,
    CryptoProperties::class,
    DeviceAuthProperties::class,
    EventResubmissionProperties::class,
    FairPlayProperties::class,
    GameCaptureProperties::class,
    GameDisconnectProperties::class,
    GameFirstMoveProperties::class,
    GameLimitsProperties::class,
    GameTimeoutProperties::class,
    LobbyLimitsProperties::class,
    LobbyStaleProperties::class,
    GeminiProperties::class,
    GeoProperties::class,
    JwtProperties::class,
    KycProperties::class,
    LiveKitProperties::class,
    MailProperties::class,
    MaintenanceProperties::class,
    MatchmakingProperties::class,
    MoneyProperties::class,
    PresenceProperties::class,
    PuzzleProperties::class,
    RecordingProperties::class,
    ReplicaProperties::class,
    LichessProperties::class,
    ChessComProperties::class,
    ReferralProperties::class,
    ReputationGatingProperties::class,
    ResponsibleProperties::class,
    SponsorProperties::class,
    StaleGameProperties::class,
    S3Properties::class,
    ServiceAccountsProperties::class,
    StompRelayProperties::class,
    PlatformArenaProperties::class,
    TelegramAuthProperties::class,
    TournamentProperties::class,
    TribunalProperties::class,
    TribunalModeratorProperties::class,
    TribunalAutoDetectProperties::class,
    TrophyProperties::class,
    WalletAuthProperties::class,
    WeeklyDigestProperties::class,
)
class ChessApplication

fun main(args: Array<String>) {
    runApplication<ChessApplication>(*args)
}
