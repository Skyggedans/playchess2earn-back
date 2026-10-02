package com.playchess2earn.chess.complaint

import com.playchess2earn.chess.complaint.dto.ComplaintCreateDto
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.core.Authentication

/**
 * A report is about the round being played when it is filed (EG-489).
 *
 * A series holds several rounds on one game id, and a guilty verdict refunds —
 * and takes out of the score — the round its case names. A case that knew
 * only its game would leave the verdict to guess.
 */
class ComplaintServiceRoundTest {
    private val complaintRepository = mock(ComplaintRepository::class.java)
    private val gameService = mock(GameService::class.java)
    private val userService = mock(UserService::class.java)
    private val tribunalPort = mock(TribunalPort::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service =
        ComplaintService(
            complaintRepository = complaintRepository,
            complaintMapper = mock(ComplaintMapper::class.java),
            gameService = gameService,
            userService = userService,
            tribunalPort = tribunalPort,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `a report names the round being played when it is filed`() {
        given(userService.getAuthenticatedUser(authentication))
            .willReturn(User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER)))
        given(gameService.getGame("g1")).willReturn(
            StompGameDto(id = "g1", whitePlayerNickname = "bob", blackPlayerNickname = "alice", currentRoundNumber = 3),
        )
        given(complaintRepository.save(nn(any(Complaint::class.java)))).willAnswer {
            val complaint = it.getArgument<Complaint>(0)

            Complaint(
                id = 5L,
                gameId = complaint.gameId,
                nickname = complaint.nickname,
                reason = complaint.reason,
                createdBy = complaint.createdBy,
                status = complaint.status,
                active = complaint.active,
            )
        }

        service.create(authentication, ComplaintCreateDto(gameId = "g1", reason = "engine moves all game"))

        verify(tribunalPort).openCaseFromComplaint(5L, "g1", 3, "bob", "alice", "engine moves all game")
    }
}
