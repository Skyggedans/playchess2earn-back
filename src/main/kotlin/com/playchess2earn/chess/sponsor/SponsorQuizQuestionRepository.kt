package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository

interface SponsorQuizQuestionRepository : JpaRepository<SponsorQuizQuestion, Long> {
    fun findAllByQuizIdOrderByPositionAsc(quizId: Long): List<SponsorQuizQuestion>

    fun deleteAllByQuizId(quizId: Long)
}
