package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.core.Authentication

/**
 * A win-trading case is about the round its finding was raised on (EG-489).
 *
 * The finding already knows it: the scan reads concluded rounds, not games,
 * and a series holds several of them on one game id.
 */
class CollusionCaseRoundTest {
    private val queryService = mock(CollusionQueryService::class.java)
    private val caseOpeningPort = mock(CaseOpeningPort::class.java)
    private val userService = mock(UserService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val controller =
        CollusionAdminController(
            queryService = queryService,
            findingRepository = mock(CollusionFindingRepository::class.java),
            addressRepository = mock(CollusionAddressRepository::class.java),
            caseOpeningPort = caseOpeningPort,
            userService = userService,
            antiCheat = AntiCheatProperties(),
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `a win-trading case names the round of its finding`() {
        given(userService.getAuthenticatedUser(authentication))
            .willReturn(User(id = 1L, email = "admin@example.com", nickname = "admin", roles = listOf(UserRole.ADMIN)))
        given(queryService.load(7L)).willReturn(
            CollusionFinding(
                id = 7L,
                type = CollusionFindingType.WIN_TRADING_PAIR,
                gameId = "g1",
                roundNumber = 2,
            ).also {
                it.nickname = "dumper"
                it.opponentNickname = "dominant"
            },
        )

        controller.openCases(authentication, 7L)

        verify(caseOpeningPort).openWinTradingCase(nn(eq("dumper")), nn(eq("g1")), eq(2), anyString(), eq(7L))
        verify(caseOpeningPort).openWinTradingCase(nn(eq("dominant")), nn(eq("g1")), eq(2), anyString(), eq(7L))
    }
}
