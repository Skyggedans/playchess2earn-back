package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

/**
 * Whether a player's camera was actually on during a recorded game.
 *
 * Until now a denied camera was silently tolerated: the game carried on, the
 * backend never heard about it, and `game_recording.status` could reach
 * COMPLETED for an mp4 containing no video at all. On a platform where the
 * camera is the answer to "was there a second screen", that is the failure mode
 * that matters — the player with something to hide is the one who declines.
 *
 * LiveKit already reports all of it; the events were being logged and dropped.
 *
 * This stays a record, feeding a report and a moderator. Enforcement belongs
 * to the capture monitor ([CaptureMonitorService], GR-PRES-17): a required
 * source down past its 30 s lapse loses the game. That is the product owner's
 * decision, made knowing that a dropped connection and a deliberately covered
 * camera look identical from here.
 */
@Entity
@Table(
    name = "camera_presence",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_camera_presence_round_participant",
            columnNames = ["game_id", "round_number", "identity"],
        ),
    ],
    indexes = [Index(name = "idx_camera_presence_game", columnList = "game_id, round_number")],
)
class CameraPresence(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "game_id", nullable = false)
    val gameId: String,
    @Column(name = "round_number", nullable = false)
    val roundNumber: Int,
    /**
     * The LiveKit participant identity: `player-{userId}`, as
     * [LiveKitService.createToken] mints it.
     */
    @Column(nullable = false)
    val identity: String,
    /** False until the player publishes a camera track at all. */
    @Column(name = "published", nullable = false)
    var hasPublished: Boolean = false,
    /** True once a published camera track was unpublished mid-game. */
    @Column(name = "went_dark", nullable = false)
    var hasGoneDark: Boolean = false,
    @Column(name = "first_published_at")
    var firstPublishedAt: Instant? = null,
    @Column(name = "last_dark_at")
    var lastDarkAt: Instant? = null,
    /** How many times the camera stopped — a flapping connection reads differently from one deliberate cut. */
    @Column(name = "dark_events", nullable = false)
    var darkEvents: Int = 0,
) : AbstractEntity()

interface CameraPresenceRepository : JpaRepository<CameraPresence, Long> {
    fun findByGameIdAndRoundNumber(
        gameId: String,
        roundNumber: Int,
    ): List<CameraPresence>

    fun findByGameIdAndRoundNumberAndIdentity(
        gameId: String,
        roundNumber: Int,
        identity: String,
    ): CameraPresence?
}
