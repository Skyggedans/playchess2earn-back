package com.playchess2earn.chess.settings

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import jakarta.persistence.*

/**
 * Per-user product settings: game preferences, privacy and notification
 * channels. One row per user, created lazily with defaults on first read.
 * The full row is replaced on every update (the client autosaves the whole
 * settings object), so fields stay immutable `val`s.
 */
@Entity
@Table(
    name = "user_settings",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["user_id"]),
    ],
)
class UserSettings(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false)
    val premove: Boolean = true,
    @Column(nullable = false)
    val autoQueen: Boolean = false,
    @Column(nullable = false)
    val confirmResign: Boolean = true,
    @Column(nullable = false)
    val moveSounds: Boolean = true,
    // Onboarding "Fair play" defaults, which nothing reads any more: a Full
    // game holds both players to their capture (EG-639), so there is no
    // per-game opt-out left to default. Both stay until the client that stops
    // reading them is deployed: the one in production casts each to a bool and
    // its settings screen breaks without them.
    @Column(nullable = false)
    val recordCameraDefault: Boolean = false,
    @Column(nullable = false)
    val recordScreenDefault: Boolean = false,
    // Free-form chessground keys (e.g. "cburnett", "brown"); the client's
    // curated subset is the source of truth, so no @Enumerated / CHECK here.
    @Column(nullable = false)
    val pieceSet: String = "cburnett",
    @Column(nullable = false)
    val boardTheme: String = "brown",
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val challengePolicy: AudiencePolicy = AudiencePolicy.EVERYONE,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val messagePolicy: AudiencePolicy = AudiencePolicy.FRIENDS,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val onlineVisibility: AudiencePolicy = AudiencePolicy.FRIENDS,
    @Column(nullable = false)
    val showRatings: Boolean = true,
    @Column(nullable = false)
    val notifyYourMovePush: Boolean = true,
    @Column(nullable = false)
    val notifyYourMoveEmail: Boolean = false,
    @Column(nullable = false)
    val notifyFriendChallengesPush: Boolean = true,
    @Column(nullable = false)
    val notifyFriendChallengesEmail: Boolean = false,
    @Column(nullable = false)
    val notifyFriendsSocialPush: Boolean = true,
    @Column(nullable = false)
    val notifyFriendsSocialEmail: Boolean = false,
    @Column(nullable = false)
    val notifyTournamentStartingPush: Boolean = true,
    @Column(nullable = false)
    val notifyTournamentStartingEmail: Boolean = true,
    @Column(nullable = false)
    val notifyPairingsPush: Boolean = true,
    @Column(nullable = false)
    val notifyPairingsEmail: Boolean = false,
    @Column(nullable = false)
    val notifyStakeSettledPush: Boolean = true,
    @Column(nullable = false)
    val notifyStakeSettledEmail: Boolean = true,
    @Column(nullable = false)
    val notifyDepositsWithdrawalsPush: Boolean = true,
    @Column(nullable = false)
    val notifyDepositsWithdrawalsEmail: Boolean = true,
    @Column(nullable = false)
    val notifyTribunalPush: Boolean = true,
    @Column(nullable = false)
    val notifyTribunalEmail: Boolean = true,
    @Column(nullable = false)
    val weeklyDigest: Boolean = false,
    /**
     * "Spectators can see me" (EG-639): one switch over the player's camera,
     * microphone and screen together, off until they turn it on. The client
     * that publishes enforces it through LiveKit's track subscription
     * permissions; it never affects the opponent or the recording.
     */
    @Column(name = "show_to_spectators", nullable = false)
    val showToSpectators: Boolean = false,
    /**
     * "Show my name in promotion winners" (EG-815): off until the player turns
     * it on. Off, a promotion's public winners feed shows their nickname
     * masked ("Mo***n"); on, in full.
     */
    @Column(name = "show_in_promo_winners", nullable = false)
    val showInPromoWinners: Boolean = false,
) : AbstractEntity()
