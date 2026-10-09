package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.shared.event.dto.DeadEventPublicationDto
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

/**
 * The event publications that failed every resubmission they were allowed
 * (EG-510), for an admin to read and delete. ADMIN-only (`WebSecurityConfig`).
 *
 * A dead publication is never resubmitted again; its row stays in
 * `event_publication` until somebody has looked at it. The list carries the
 * event as Modulith serialized it -- what the listener would have been given
 * -- and is capped: a listener broken for a day can leave thousands.
 * Deleting one drops the event for good; only a dead one can be deleted, so a
 * publication still being resubmitted is never lost here.
 */
@RestController
@RequestMapping("/admin/event-publications")
class AdminEventPublicationController(
    private val attempts: EventPublicationAttempts,
) {
    @GetMapping("/dead")
    fun dead(): List<DeadEventPublicationDto> =
        attempts.findDead(LIST_LIMIT).map {
            DeadEventPublicationDto(
                id = it.id.toString(),
                listener = it.listenerId,
                eventType = it.eventType,
                event = it.serializedEvent,
                publishedAt = it.publishedAt.toString(),
                attempts = it.attempts,
                lastAttemptAt = it.lastAttemptAt.toString(),
                deadAt = it.deadAt.toString(),
            )
        }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) {
        if (!attempts.deleteDead(id)) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "No dead event publication $id")
        }
    }

    private companion object {
        const val LIST_LIMIT = 200
    }
}
