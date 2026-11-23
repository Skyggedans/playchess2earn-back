package com.playchess2earn.chess.analysis

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

interface CoachQuestionUsageRepository : JpaRepository<CoachQuestionUsage, Long> {
    /**
     * Counts one more question on the player's day if the day has room under
     * [limit]: 1 when it was counted, 0 when the day is already full. The
     * day's first question is always counted; a [limit] below 1 is the
     * caller's to refuse before it gets here.
     *
     * One conditional upsert, so two questions sent at once cannot both take
     * the last free one: the second waits on the first's row lock and then
     * finds the count at the limit. Native `ON CONFLICT` rather than
     * read-then-save, for the reason the sponsor counters give (EG-622).
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
        insert into coach_question_usage (user_id, day, questions, created_at, updated_at)
        values (:userId, :day, 1, now(), now())
        on conflict (user_id, day)
        do update set questions = coach_question_usage.questions + 1, updated_at = now()
        where coach_question_usage.questions < :limit
        """,
        nativeQuery = true,
    )
    fun reserve(
        @Param("userId") userId: Long,
        @Param("day") day: LocalDate,
        @Param("limit") limit: Int,
    ): Int

    /** Gives back a question whose answer never came. */
    @IgnorableReturnValue
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query(
        value = """
        update coach_question_usage set questions = questions - 1, updated_at = now()
        where user_id = :userId and day = :day and questions > 0
        """,
        nativeQuery = true,
    )
    fun release(
        @Param("userId") userId: Long,
        @Param("day") day: LocalDate,
    ): Int

    /** Questions the player has asked on [day]; 0 before the first. */
    @Query(
        value = "select coalesce(max(questions), 0) from coach_question_usage where user_id = :userId and day = :day",
        nativeQuery = true,
    )
    fun questionsOn(
        @Param("userId") userId: Long,
        @Param("day") day: LocalDate,
    ): Int
}
