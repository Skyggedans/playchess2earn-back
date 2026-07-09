package com.playchess2earn.chess.game

import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/admin/games")
class AdminGameController(
    private val cleanupService: StaleGameCleanupService,
) {
    /** Abandon stale in-progress games and reconcile orphaned LiveKit rooms. ADMIN-only. */
    @PostMapping("/cleanup")
    fun cleanup(): CleanupResult = cleanupService.cleanup()
}
