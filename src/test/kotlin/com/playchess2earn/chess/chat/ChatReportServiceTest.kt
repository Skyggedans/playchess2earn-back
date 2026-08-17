package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import java.util.Optional
import java.util.UUID

class ChatReportServiceTest {
    private val chatReportRepository = mock(ChatReportRepository::class.java)
    private val chatRepository = mock(ChatRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val rateLimiter = mock(ChatRateLimiter::class.java)
    private val chatCasePort = mock(ChatCasePort::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service = ChatReportService(chatReportRepository, chatRepository, userService, rateLimiter, chatCasePort)

    private val reporter = User(id = 7L, email = "r@example.com", nickname = "reporter", roles = listOf(UserRole.USER))
    private val author = User(id = 8L, email = "a@example.com", nickname = "rude", roles = listOf(UserRole.USER))

    private val messageId = UUID.randomUUID()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(reporter)
        given(rateLimiter.checkReport(anyLong())).willReturn(true)
        given(chatReportRepository.save(nn(any(ChatReport::class.java)))).willAnswer { it.getArgument(0) }
        given(chatCasePort.openChatAbuseCase(nn(anyString()), nn(anyString()), nn(anyString()))).willReturn(99L)

        givenMessage(author, "you play like a rock")
    }

    private fun givenMessage(
        from: User?,
        text: String,
    ) {
        given(chatRepository.findById(messageId)).willReturn(
            Optional.of(
                ChatMessage(
                    id = messageId,
                    type = ChatMessageType.TOURNAMENT,
                    content = text,
                    lobbyGameId = "arena-1",
                    fromUser = from,
                ),
            ),
        )
    }

    private fun report(reason: String? = "rude") = service.report(authentication, messageId.toString(), reason)

    private fun refusal(reason: String? = "rude") = catchThrowableOfType(ApiException::class.java) { report(reason) }

    @Test
    fun `a report opens a case carrying the reported text as evidence`() {
        // Unlike a game report, where the panel replays the board, the whole of
        // a chat case is what was said.
        report()

        verify(chatCasePort).openChatAbuseCase("rude", "reporter", "you play like a rock")
    }

    @Test
    fun `the report records the room and the case it opened`() {
        report()

        val saved = ArgumentCaptor.forClass(ChatReport::class.java)

        verify(chatReportRepository).save(nn(saved.capture()))

        assertThat(saved.value.messageId).isEqualTo(messageId)
        assertThat(saved.value.roomKey).isEqualTo("arena-1")
        assertThat(saved.value.accusedNickname).isEqualTo("rude")
        assertThat(saved.value.reporterNickname).isEqualTo("reporter")
        assertThat(saved.value.caseId).isEqualTo(99L)
    }

    @Test
    fun `reporting your own message is refused`() {
        givenMessage(reporter, "my own words")

        assertThat(refusal().statusCode).isEqualTo(HttpStatus.BAD_REQUEST)

        verify(chatCasePort, never()).openChatAbuseCase(nn(anyString()), nn(anyString()), nn(anyString()))
    }

    @Test
    fun `a SYSTEM message has no author to accuse`() {
        givenMessage(null, "waiting for an opponent")

        assertThat(refusal().statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `reporting the same message twice opens nothing further`() {
        // Ten clicks on one line are one person's opinion, not ten pieces of
        // evidence — and the second click must not cost a Tribunal review.
        given(chatReportRepository.existsByMessageIdAndReporterNickname(nn(any(UUID::class.java)), nn(anyString())))
            .willReturn(true)

        report()

        verify(chatCasePort, never()).openChatAbuseCase(nn(anyString()), nn(anyString()), nn(anyString()))
        verify(chatReportRepository, never()).save(nn(any(ChatReport::class.java)))
    }

    @Test
    fun `a report flood is refused before it reaches the Tribunal queue`() {
        // The button is otherwise a flood vector aimed at volunteer reviewers'
        // attention, which is scarcer than screen space.
        given(rateLimiter.checkReport(anyLong())).willReturn(false)

        assertThat(refusal().statusCode).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)

        verify(chatCasePort, never()).openChatAbuseCase(nn(anyString()), nn(anyString()), nn(anyString()))
    }

    @Test
    fun `a report is still recorded when a case already stands`() {
        // The port dedupes to one open case per accused; the report itself is
        // still evidence that a second person objected.
        given(chatCasePort.openChatAbuseCase(nn(anyString()), nn(anyString()), nn(anyString()))).willReturn(null)

        report()

        val saved = ArgumentCaptor.forClass(ChatReport::class.java)

        verify(chatReportRepository).save(nn(saved.capture()))

        assertThat(saved.value.caseId).isNull()
    }

    @Test
    fun `a malformed message id is a bad request, not a server fault`() {
        assertThat(
            catchThrowableOfType(ApiException::class.java) {
                service.report(authentication, "not-a-uuid", null)
            }.statusCode,
        ).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `an unknown message is a not found`() {
        given(chatRepository.findById(messageId)).willReturn(Optional.empty())

        assertThat(refusal().statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }
}
