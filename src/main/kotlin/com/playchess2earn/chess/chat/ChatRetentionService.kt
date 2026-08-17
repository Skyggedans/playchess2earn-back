package com.playchess2earn.chess.chat

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * Deletes chat older than the retention window.
 *
 * Chat is free-text user content, attributed by nickname and user id, served
 * without authentication from the public history endpoints, and until now kept
 * forever — `UserService.delete` is a soft `enabled = false` and erases nothing.
 * The arena room did not change that in kind but it did in degree: the audience
 * is the whole platform rather than two people at a board.
 *
 * A retention window is the smaller of the two honest answers. It bounds the
 * exposure without pretending to be an erasure path: a deletion *request* still
 * needs one, and none exists for anything yet. That remains open work — this
 * makes the default state finite rather than infinite.
 *
 * Deliberately not applied to `chat_reports`: a report is an accusation of one
 * named person by another and part of a Tribunal case's provenance, so it
 * follows the case's own retention, not the room's.
 *
 * A swept message does not blank an open case — `TribunalCase.evidence` is a
 * *copy* of the text taken when the case was opened, not a reference to the row.
 */
@Service
class ChatRetentionService(
    private val chatRepository: ChatRepository,
    private val limits: ChatLimitsProperties,
) {
    /** Deletes messages older than the window. Returns how many went. */
    @Transactional
    fun sweep(): Int {
        val retention = limits.retention ?: return 0

        val cutoff =
            Date.from(
                java.time.Instant
                    .now()
                    .minus(retention),
            )

        // Batched: a first sweep on a long-lived database can face a very large
        // backlog, and one statement holding a lock over all of it is worse than
        // several passes.
        var deleted = 0

        while (true) {
            val batch = chatRepository.findTop500ByCreatedAtBefore(cutoff)

            if (batch.isEmpty()) break

            chatRepository.deleteAll(batch)
            deleted += batch.size

            if (batch.size < 500) break
        }

        if (deleted > 0) log.info("Chat retention swept {} messages older than {}", deleted, cutoff)

        return deleted
    }

    private companion object {
        private val log = LoggerFactory.getLogger(ChatRetentionService::class.java)
    }
}
