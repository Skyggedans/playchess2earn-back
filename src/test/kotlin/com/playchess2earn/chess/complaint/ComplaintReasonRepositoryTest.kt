package com.playchess2earn.chess.complaint

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.acceptedLength
import com.playchess2earn.chess.complaint.dto.ComplaintCreateDto
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * A dispute is stored with everything its form accepts, against Postgres
 * (EG-500).
 *
 * The game's dispute dialog takes 500 characters; `complaints.reason` was the
 * varchar(255) an unqualified String gets. A player who explained a dispute in
 * more than 255 characters got a 409, and neither the complaint nor the
 * Tribunal case it opens was recorded.
 */
class ComplaintReasonRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var complaints: ComplaintRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Test
    fun `a reason as long as the dispute form accepts is stored whole`() {
        val accepted = acceptedLength(ComplaintCreateDto::class, "reason")
        val reason = "My opponent let the clock run down in a lost position, then left the game. ".repeat(10).take(accepted)

        val id =
            complaints
                .save(
                    Complaint(
                        gameId = "kt1999ab",
                        nickname = "suspect",
                        reason = reason,
                        createdBy = "zoe",
                        status = ComplaintStatus.PENDING,
                    ),
                ).id!!

        entityManager.flush()
        entityManager.clear()

        assertThat(complaints.findById(id).get().reason).isEqualTo(reason).hasSizeGreaterThan(255)
    }
}
