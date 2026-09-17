package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.clienterror.dto.ClientErrorGroupDto
import com.playchess2earn.chess.clienterror.dto.ClientErrorPageDto
import com.playchess2earn.chess.clienterror.dto.toDto
import org.springframework.data.domain.PageRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Reading what the client reported. ADMIN only, by the security config's
 * path rule — the admin prefix has no blanket rule, so the entry there is
 * the whole protection.
 *
 * Timestamps in and out are epoch millis: the wire mapper has no JSR-310
 * module, and every newer DTO in the repo already speaks millis.
 */
@RestController
@RequestMapping("/admin/client-errors")
class AdminClientErrorController(
    private val repository: ClientErrorRepository,
) {
    /** Newest first, narrowed by whichever of [kind], [userId] and [since] are given. */
    @GetMapping
    fun list(
        @RequestParam(required = false) kind: String?,
        @RequestParam(required = false) userId: Long?,
        @RequestParam(required = false) since: Long?,
        @RequestParam(required = false, defaultValue = "0") page: Int,
        @RequestParam(required = false, defaultValue = "50") size: Int,
    ): ClientErrorPageDto {
        // Clamped once and echoed as clamped: the envelope must say what the
        // query ran with, or a caller paging by `size` skips rows.
        val pageSize = size.coerceIn(1, MAX_PAGE_SIZE)
        val found =
            repository.search(
                kind = kind?.trim()?.uppercase()?.takeIf { it.isNotEmpty() },
                userId = userId,
                // Always bound: the query cannot type a null timestamp (see the repository).
                since = since?.let { Date(it) } ?: Date(0),
                pageable = PageRequest.of(page, pageSize),
            )

        return ClientErrorPageDto(
            items = found.content.map { it.toDto() },
            total = found.totalElements,
            page = page,
            size = pageSize,
        )
    }

    /** The loudest groups since [since] (default: the last 24 hours). */
    @GetMapping("/summary")
    fun summary(
        @RequestParam(required = false) since: Long?,
        @RequestParam(required = false, defaultValue = "50") limit: Int,
    ): List<ClientErrorGroupDto> {
        val from = since?.let { Date(it) } ?: Date.from(Instant.now().minus(DEFAULT_SUMMARY_WINDOW))

        return repository
            .summarise(from, PageRequest.of(0, limit.coerceIn(1, MAX_PAGE_SIZE)))
            .map { it.toDto() }
    }

    private companion object {
        const val MAX_PAGE_SIZE = 200
        val DEFAULT_SUMMARY_WINDOW: Duration = Duration.ofHours(24)
    }
}
