package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository


interface TribunalVoteRepository : JpaRepository<TribunalVote, Long> {
    fun findAllByCaseId(caseId: Long): List<TribunalVote>

    fun findByCaseIdAndReviewerNickname(caseId: Long, reviewerNickname: String): TribunalVote?

    fun findAllByReviewerNickname(reviewerNickname: String): List<TribunalVote>

    fun findAllByCaseIdIn(caseIds: Collection<Long>): List<TribunalVote>
}
