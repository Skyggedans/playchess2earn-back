package com.playchess2earn.chess.livekit

import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.Date

/**
 * Deletes a round's recording once it is past keeping (EG-639).
 *
 * A recording carries the players' cameras and, with Full capture, their
 * screens, and it used to be kept forever. The owner's decision: 30 days after
 * the round's recording ends — the window the fair-play auto-detection sweeps
 * (`fairplay.sweep-window`), so nothing it could still open a case about is
 * gone — and longer only while a case about the game needs it: open, escalated
 * to staff, or resolved and still appealable, through the end of its appeal
 * window. Which games are held is the tribunal's answer, through
 * [RecordingReviewPort]; this is a sweep over the rows rather than a bucket
 * lifecycle rule because that answer is case state. The create form's note
 * says "kept 30 days".
 *
 * A recording is deleted by its round's prefix, not by the key the egress
 * reported: a round with no key — egress never reported back — or with a
 * second file from a restart is cleaned as well. Then, in a transaction of its
 * own, the row is stamped [GameRecording.purgedAt] and loses its key and
 * location, so it is never read here again and hands out no URL.
 *
 * One try/catch per recording: a delete that fails leaves its row untouched,
 * to be tried on the next pass, and the pass goes on to the rest.
 */
@Service
class RecordingRetentionService(
    private val repo: GameRecordingRepository,
    private val review: RecordingReviewPort,
    private val storage: RecordingStorage,
    private val liveKitProps: LiveKitProperties,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = TransactionTemplate(transactionManager)

    /**
     * One pass; returns how many recordings were purged.
     *
     * Read [PAGE_SIZE] at a time, oldest first, until a page comes back short.
     * Held and failed rows stay candidates, so a pass that stopped at its
     * first page would read the same held page every time once that many
     * piled up, and never reach a recording behind them. The rows a purge
     * takes out of the window let later ones move up into a page already
     * read; those wait for the next pass.
     */
    fun purgeExpired(now: Instant): Int {
        val endedBefore = now.minus(liveKitProps.recordingRetention)
        val createdBefore = Date.from(endedBefore)
        var purged = 0
        var page = 0

        do {
            val batch = repo.findPurgeCandidates(endedBefore, createdBefore, PageRequest.of(page++, PAGE_SIZE))
            val held = review.heldGameIds(batch.map { it.gameId }.toSet(), Date.from(now))

            purged += batch.filterNot { it.gameId in held }.count { purge(it, now) }
        } while (batch.size == PAGE_SIZE)

        return purged
    }

    private fun purge(
        recording: GameRecording,
        now: Instant,
    ): Boolean =
        try {
            val deleted = storage.deletePrefix(recordingPrefix(recording.gameId, recording.roundNumber))

            transactions.executeWithoutResult {
                val row = repo.findById(recording.id).orElse(null) ?: return@executeWithoutResult

                row.purgedAt = now
                row.s3Key = null
                row.location = null
                repo.save(row)
            }

            log.info("Recording of game {} round {} purged: {} objects deleted", recording.gameId, recording.roundNumber, deleted)

            true
        } catch (e: Exception) {
            log.warn(
                "Recording of game {} round {} could not be purged; the next pass tries again: {}",
                recording.gameId,
                recording.roundNumber,
                e.message,
            )

            false
        }

    private companion object {
        /** Rows read per query. */
        const val PAGE_SIZE = 200

        private val log = LoggerFactory.getLogger(RecordingRetentionService::class.java)
    }
}
