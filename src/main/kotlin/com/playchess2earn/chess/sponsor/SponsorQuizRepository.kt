package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorQuizRepository : JpaRepository<SponsorQuiz, Long> {
    fun findByMissionId(missionId: Long): SponsorQuiz?

    /** The quizzes of many missions in one query. A mission with none written has no row. */
    fun findAllByMissionIdIn(missionIds: Collection<Long>): List<SponsorQuiz>

    fun findAllByStatus(status: SponsorQuizStatus): List<SponsorQuiz>
}
