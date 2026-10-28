package com.playchess2earn.chess.sponsor

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface SponsorQuizRepository : JpaRepository<SponsorQuiz, Long> {
    fun findByMissionId(missionId: Long): SponsorQuiz?

    /** The quizzes of many missions in one query. A mission with none written has no row. */
    fun findAllByMissionIdIn(missionIds: Collection<Long>): List<SponsorQuiz>

    fun findAllByStatus(status: SponsorQuizStatus): List<SponsorQuiz>

    /**
     * The review queue, with the brand that wrote each quiz (EG-629).
     *
     * The row carries the brand's slug and name, which live three lazy
     * associations away — quiz → mission → campaign → sponsor — so walking
     * them per row was three selects a quiz on a page that exists to be
     * scanned. `open-in-view` answered every one of them, which is why it
     * never looked like a fault.
     */
    @Query(
        """
            SELECT q FROM SponsorQuiz q
            JOIN FETCH q.mission m
            JOIN FETCH m.campaign c
            JOIN FETCH c.sponsor
            WHERE q.status = :status
        """,
    )
    fun findPendingWithBrand(
        @Param("status") status: SponsorQuizStatus,
    ): List<SponsorQuiz>
}
