package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

/**
 * What one player agreed to keep live at one Full board, and when: the consent
 * record a dispute points to (EG-639).
 *
 * The player's explicit choice in that game — picking Full, or pressing Join
 * on a Rec row — together with the browser's grant is the consent, and this
 * row is the server's record of it. Camera and microphone are always
 * required; the screen is too when the player's device said it can share one
 * (`screenCapable`).
 *
 * One row per board and player, written once by the create, accept or search
 * that seated them and never updated. A rematch round reuses it, and it is
 * keyed by the player rather than the side because the seats swap between
 * rounds (EG-501). [lobbyId] is also the game's id, since a game takes its
 * lobby's (`@MapsId`).
 *
 * [lobbyId] is a plain scalar with no foreign key, as
 * `TournamentVisit.tournamentId` is: an evidence row must never be what blocks
 * or cascades a lobby delete.
 */
@Entity
@Table(
    name = "seat_capture_consent",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_seat_capture_consent_lobby_user", columnNames = ["lobby_id", "user_id"]),
    ],
)
class SeatCaptureConsent(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "lobby_id", nullable = false, length = 16)
    val lobbyId: String,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "requires_camera", nullable = false)
    val requiresCamera: Boolean,
    @Column(name = "requires_microphone", nullable = false)
    val requiresMicrophone: Boolean,
    /** The device said it can share a whole screen, so the screen is required. */
    @Column(name = "requires_screen", nullable = false)
    val requiresScreen: Boolean,
    /** When the create, accept or search that seated the player declared it. */
    @Column(name = "declared_at", nullable = false)
    val declaredAt: Instant,
) : AbstractEntity()

/** The sources this seat must keep live (GR-PRES-17). */
val SeatCaptureConsent.requiredSources: Set<CaptureSource>
    get() =
        setOfNotNull(
            CaptureSource.CAMERA.takeIf { requiresCamera },
            CaptureSource.MICROPHONE.takeIf { requiresMicrophone },
            CaptureSource.SCREEN_SHARE.takeIf { requiresScreen },
        )

interface SeatCaptureConsentRepository : JpaRepository<SeatCaptureConsent, Long> {
    fun findByLobbyIdAndUserId(
        lobbyId: String,
        userId: Long,
    ): SeatCaptureConsent?
}
