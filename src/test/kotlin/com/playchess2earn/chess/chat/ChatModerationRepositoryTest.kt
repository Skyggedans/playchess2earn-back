package com.playchess2earn.chess.chat

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant

/**
 * Hiding a convicted line and restoring it on appeal, against a real Postgres
 * (EG-499).
 *
 * Hiding used to save a rebuilt copy of the row, and the copy carried every
 * column but the two inherited timestamps, so the flush wrote
 * `created_at = NULL`. A line restored on appeal then failed the whole room's
 * history read, and retention never swept a hidden one. A mocked repository
 * never sees what a flush writes, so these go through the real one; each step
 * runs in a session of its own, and every read comes from the database.
 */
class ChatModerationRepositoryTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var chatReportRepository: ChatReportRepository

    @Autowired
    private lateinit var userRepository: UserRepository

    @Autowired
    private lateinit var entityManager: TestEntityManager

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    private fun moderation() = ChatModerationService(chatRepository, chatReportRepository)

    /** The accused, who wrote every line here. */
    private val author by lazy {
        userRepository.saveAndFlush(
            User(email = "rude@example.com", nickname = "rude", roles = listOf(UserRole.USER)),
        )
    }

    private fun post(content: String) =
        chatRepository.saveAndFlush(
            ChatMessage(type = ChatMessageType.TOURNAMENT, content = content, lobbyGameId = "arena-1", fromUser = author),
        )

    /** Everything written so far is in the database, and nothing is remembered. */
    private fun fresh() {
        entityManager.flush()
        entityManager.clear()
    }

    private fun reload(message: ChatMessage) = chatRepository.findById(message.id!!).orElseThrow()

    /** When the line was posted, as the database holds it. */
    private fun postedAt(message: ChatMessage): Instant {
        fresh()

        return reload(message).createdAt!!.toInstant()
    }

    /** `created_at` is set by Hibernate; the retention test needs a line that looks old. */
    private fun age(
        message: ChatMessage,
        to: Instant,
    ) {
        jdbc.update("update chat_messages set created_at = ? where id = ?", Timestamp.from(to), message.id)
    }

    /**
     * A report under [caseId] and the GUILTY verdict that hides it, in a later
     * session than the post, as a verdict always is. Returns how many lines the
     * verdict hid.
     */
    private fun convict(
        message: ChatMessage,
        caseId: Long,
    ): Int {
        chatReportRepository.saveAndFlush(
            ChatReport(
                messageId = message.id!!,
                roomKey = message.lobbyGameId,
                reporterNickname = "reporter-$caseId",
                accusedNickname = "rude",
                caseId = caseId,
            ),
        )

        fresh()

        val hidden = moderation().hideReportedMessages(caseId)

        fresh()

        return hidden
    }

    @Test
    fun `hiding keeps the time the line was posted`() {
        val line = post("the line the Tribunal judged")
        val posted = postedAt(line)

        assertThat(convict(line, caseId = 4242L)).isEqualTo(1)

        val hidden = reload(line)

        assertThat(hidden.hidden).isTrue()
        assertThat(hidden.hiddenByCaseId).isEqualTo(4242L)
        assertThat(hidden.createdAt?.toInstant()).isEqualTo(posted)
        // The evidence the panel judged, still whole and still its author's.
        assertThat(hidden.content).isEqualTo("the line the Tribunal judged")
        assertThat(hidden.fromUser?.nickname).isEqualTo("rude")
    }

    @Test
    fun `an appeal brings the line back with the time it was posted`() {
        val line = post("the line the Tribunal judged")
        val posted = postedAt(line)

        convict(line, caseId = 4242L)

        assertThat(moderation().unhideMessages(4242L)).isEqualTo(1)

        fresh()

        val restored = reload(line)

        assertThat(restored.hidden).isFalse()
        assertThat(restored.hiddenByCaseId).isNull()
        assertThat(restored.createdAt?.toInstant()).isEqualTo(posted)
    }

    @Test
    fun `retention sweeps a hidden line once it is past the window`() {
        val line = post("the line the Tribunal judged")

        age(line, Instant.now().minus(Duration.ofDays(40)))

        convict(line, caseId = 4242L)

        val retention = ChatRetentionService(chatRepository, ChatLimitsProperties(retention = Duration.ofDays(30)))

        assertThat(retention.sweep()).isEqualTo(1)

        fresh()

        assertThat(chatRepository.findById(line.id!!)).isEmpty()
    }

    @Test
    fun `a line one case hid stays that case's when a second convicts it too`() {
        val line = post("reported twice")

        convict(line, caseId = 4242L)

        assertThat(convict(line, caseId = 4343L)).isZero()
        assertThat(reload(line).hiddenByCaseId).isEqualTo(4242L)

        // So overturning the second verdict does not bring the line back.
        assertThat(moderation().unhideMessages(4343L)).isZero()

        fresh()

        assertThat(reload(line).hidden).isTrue()
    }

    @Test
    fun `an appeal restores only what its own case hid`() {
        val first = post("judged by one panel")
        val second = post("judged by another")

        convict(first, caseId = 4242L)
        convict(second, caseId = 4343L)

        assertThat(moderation().unhideMessages(4242L)).isEqualTo(1)

        fresh()

        assertThat(reload(first).hidden).isFalse()
        assertThat(reload(second).hidden).isTrue()
        assertThat(reload(second).hiddenByCaseId).isEqualTo(4343L)
    }
}
