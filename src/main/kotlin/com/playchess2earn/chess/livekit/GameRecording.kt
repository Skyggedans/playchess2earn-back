package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.JoinColumns
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

/**
 * Per-round recording state. A rematch gets a separate egress and S3 object.
 *
 * Row lifecycle:
 *   REQUESTING - row committed before invoking LiveKit, closing the webhook race.
 *   STARTING - `RecordingService.start` received an egress id.
 *   RECORDING — `egress_started` webhook arrived; [recordingStartedAt] is the
 *               authoritative time-zero for move offsets.
 *   FINALIZING — `RecordingService.stop` issued stopEgress; awaiting
 *                `egress_ended` webhook for the final file metadata.
 *   COMPLETED — `egress_ended` webhook received with EGRESS_COMPLETE. The
 *               mp4 is in S3 at [s3Key] (or [location] for the full URL).
 *   FAILED    — `egress_ended` arrived with EGRESS_FAILED/ABORTED, or the
 *               start call itself threw before [egressId] was assigned.
 */
@Entity
@Table(
    name = "game_recording",
    uniqueConstraints = [UniqueConstraint(columnNames = ["game_id", "round_number"])],
)
class GameRecording(
    @Id
    @Column(name = "id")
    val id: String,
    @Column(name = "game_id", nullable = false)
    val gameId: String,
    @Column(name = "round_number", nullable = false)
    val roundNumber: Int,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumns(
        JoinColumn(name = "game_id", referencedColumnName = "game_id", insertable = false, updatable = false),
        JoinColumn(name = "round_number", referencedColumnName = "number", insertable = false, updatable = false),
    )
    val round: GameRound? = null,
    @Column(unique = true)
    var egressId: String? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    var status: RecordingStatus,
    /** S3 object key (path within bucket). Populated on `egress_ended`. */
    @Column
    var s3Key: String? = null,
    /** Full upload location reported by Egress (may include endpoint host). */
    @Column
    var location: String? = null,
    /** Authoritative time-zero for move offsets. Set on `egress_started`. */
    @Column
    var recordingStartedAt: Instant? = null,
    /** When `egress_ended` was received. */
    @Column
    var recordingEndedAt: Instant? = null,
    @Column
    var durationMs: Long? = null,
    @Column
    var fileSizeBytes: Long? = null,
    @Column(length = 1024)
    var error: String? = null,
) : AbstractEntity()

enum class RecordingStatus {
    REQUESTING,
    STARTING,
    RECORDING,
    FINALIZING,
    COMPLETED,
    FAILED,
}

interface GameRecordingRepository : JpaRepository<GameRecording, String> {
    fun findByEgressId(egressId: String): GameRecording?

    fun findByGameIdAndRoundNumber(
        gameId: String,
        roundNumber: Int,
    ): GameRecording?

    fun findFirstByGameIdAndStatusInOrderByRoundNumberDesc(
        gameId: String,
        status: Collection<RecordingStatus>,
    ): GameRecording?

    /**
     * The round a live event belongs to.
     *
     * Participant and track webhooks name the room — which is the game — but not
     * the round, and a rematch series records one round at a time. The newest row
     * is the one being recorded now.
     */
    fun findFirstByGameIdOrderByRoundNumberDesc(gameId: String): GameRecording?
}
