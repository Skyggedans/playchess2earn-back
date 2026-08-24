package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorQuizRepository : JpaRepository<SponsorQuiz, Long> {
    fun findByMissionId(missionId: Long): SponsorQuiz?

    fun findAllByStatus(status: SponsorQuizStatus): List<SponsorQuiz>
}
