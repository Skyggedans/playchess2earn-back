package com.playchess2earn.chess.chat

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.acceptedLength
import com.playchess2earn.chess.chat.dto.ChatReportCreateDto
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * A chat report is stored with everything its form accepts, against Postgres
 * (EG-500).
 *
 * `chat_reports.reason` was the varchar(255) an unqualified String gets, and
 * nothing bounded the reporter's note: a reporter who pasted the surrounding
 * messages for context got a 409, and the CHAT_ABUSE case opened in the same
 * transaction was rolled back with the report.
 */
class ChatReportReasonRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var reports: ChatReportRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Test
    fun `a reason as long as the report form accepts is stored whole`() {
        val accepted = acceptedLength(ChatReportCreateDto::class, "reason")
        val reason = "He has been writing this after every move for the whole game: ".repeat(10).take(accepted)

        val id =
            reports
                .save(
                    ChatReport(
                        messageId = UUID.randomUUID(),
                        roomKey = "kt1999ab",
                        reporterNickname = "zoe",
                        accusedNickname = "suspect",
                        reason = reason,
                    ),
                ).id!!

        entityManager.flush()
        entityManager.clear()

        assertThat(reports.findById(id).get().reason).isEqualTo(reason).hasSizeGreaterThan(255)
    }
}
