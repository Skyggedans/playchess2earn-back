package com.playchess2earn.chess.backfill

import org.springframework.data.jpa.repository.JpaRepository

interface BackfillRunRepository : JpaRepository<BackfillRun, Long> {
    fun findTop50ByOrderByStartedAtDesc(): List<BackfillRun>

    fun findAllByRunnerOrderByStartedAtDesc(runner: String): List<BackfillRun>
}
