package com.playchess2earn.chess.maintenance

import com.playchess2earn.chess.maintenance.dto.AdminMaintenanceDto
import com.playchess2earn.chess.maintenance.dto.OpenMaintenanceRequest
import com.playchess2earn.chess.shared.maintenance.MaintenanceProperties
import jakarta.validation.Valid
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController


/**
 * Raising and lowering the maintenance wall without a deploy. ADMIN-only.
 *
 * The config flag ([MaintenanceProperties.enabled]) stays as it was and still
 * wins: it is the one that works when the database is the thing being worked on,
 * and it is set at deploy time. This endpoint is the other case — the far more
 * common one — where the platform is up enough to be told to stop.
 *
 * Exempt from its own wall (see `MaintenanceInterceptor`), or the wall could
 * never be lowered from outside.
 */
@RestController
@RequestMapping("/admin/maintenance")
class AdminMaintenanceController(
    private val maintenanceWindowService: MaintenanceWindowService,
    private val maintenanceStateAdapter: MaintenanceStateAdapter,
    private val maintenanceProperties: MaintenanceProperties,
) {
    @GetMapping
    fun current(): AdminMaintenanceDto = describe()

    @PostMapping
    fun open(@Valid @RequestBody request: OpenMaintenanceRequest): AdminMaintenanceDto {
        maintenanceWindowService.open(
            endsAt = request.endsAt,
            note = request.note,
            openedBy = currentActor(),
        )

        // Local eviction, so the admin's own next request already sees the wall
        // rather than waiting out the cache they cannot see.
        maintenanceStateAdapter.invalidate()

        return describe()
    }

    @DeleteMapping
    fun close(): AdminMaintenanceDto {
        maintenanceWindowService.close()
        maintenanceStateAdapter.invalidate()

        return describe()
    }

    private fun describe(): AdminMaintenanceDto {
        val window = maintenanceWindowService.current()

        return AdminMaintenanceDto(
            enabled = maintenanceProperties.enabled || window != null,
            startedAt = window?.startedAt?.toString(),
            endsAt = (window?.endsAt ?: maintenanceProperties.backAt)?.toString(),
            note = window?.note ?: maintenanceProperties.note?.takeIf { it.isNotBlank() },
            forcedByConfig = maintenanceProperties.enabled,
        )
    }

    private fun currentActor(): String? =
        SecurityContextHolder.getContext().authentication?.name
}
