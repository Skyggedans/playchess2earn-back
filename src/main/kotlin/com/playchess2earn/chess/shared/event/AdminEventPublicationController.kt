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

/** Scaffolding (EG-510, RED). */
@RestController
@RequestMapping("/admin/event-publications")
class AdminEventPublicationController(
    private val attempts: EventPublicationAttempts,
) {
    @GetMapping("/dead")
    fun dead(): List<DeadEventPublicationDto> =
        attempts.findDead().map {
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
}
