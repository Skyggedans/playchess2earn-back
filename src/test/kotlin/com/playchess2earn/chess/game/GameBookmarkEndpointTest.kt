package com.playchess2earn.chess.game

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/**
 * Marking and unmarking a game over REST (EG-655).
 *
 * The bookmark belongs to whoever is signed in — never to an id in the path —
 * so these pin that the endpoints act for the authenticated user and nobody
 * else. That the write itself is idempotent is `GameBookmarkRepositoryTest`'s
 * business, on a real Postgres.
 */
class GameBookmarkEndpointTest {
    private val history = mock(GameHistoryService::class.java)
    private val userService = mock(UserService::class.java)

    private val reader =
        User(
            id = 7L,
            email = "reader@example.test",
            nickname = "reader",
            roles = listOf(UserRole.USER),
        )

    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(
                GameController(
                    mock(GameService::class.java),
                    history,
                    mock(HeadToHeadService::class.java),
                    userService,
                ),
            ).build()

    private val authentication: Authentication =
        UsernamePasswordAuthenticationToken(reader.nickname, null, emptyList())

    @Test
    fun `marking a game marks it for whoever is signed in`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(reader)

        mvc
            .perform(put("/game/abc123/bookmark").principal(authentication))
            .andExpect(status().isNoContent)

        verify(history).bookmark(userId = 7L, gameId = "abc123")
    }

    @Test
    fun `unmarking it unmarks only theirs`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(reader)

        mvc
            .perform(delete("/game/abc123/bookmark").principal(authentication))
            .andExpect(status().isNoContent)

        verify(history).unbookmark(userId = 7L, gameId = "abc123")
    }
}
