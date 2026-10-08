package com.playchess2earn.chess.session

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.shared.web.RevokedSockets
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import java.util.UUID

/**
 * A sign-in from a browser with a long User-Agent, against Postgres (EG-500).
 *
 * Every sign-in — password, Google, wallet — creates its session row before any
 * token is minted. SessionService keeps up to 1024 characters of the
 * User-Agent, the width the migration gave the column, but `ddl-auto: update`
 * had narrowed it to the varchar(255) of an unqualified String: anything
 * between 256 and 1024 characters (an in-app browser, a desktop browser
 * carrying a list of extensions) failed the insert, and with it the whole
 * sign-in.
 */
class SessionUserAgentRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var sessions: AuthSessionRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val service by lazy {
        SessionService(
            sessions,
            mock(TokenDenylistService::class.java),
            mock(RevokedSockets::class.java),
            AccountStatusProvider { true },
        )
    }

    private fun signIn(userAgent: String): String {
        val sid = service.create(7, MockHttpServletRequest().apply { addHeader("User-Agent", userAgent) })

        entityManager.flush()
        entityManager.clear()

        return sessions.findById(UUID.fromString(sid)).get().userAgent!!
    }

    @Test
    fun `a 1024-character User-Agent is kept whole`() {
        val userAgent = "Mozilla/5.0 (Linux; Android 14) ".padEnd(1024, 'x')

        assertThat(signIn(userAgent)).isEqualTo(userAgent)
    }

    @Test
    fun `a longer one is kept to its first 1024 characters, and the sign-in still succeeds`() {
        val userAgent = "Mozilla/5.0 (Linux; Android 14) ".padEnd(4096, 'x')

        assertThat(signIn(userAgent)).isEqualTo(userAgent.take(1024))
    }
}
