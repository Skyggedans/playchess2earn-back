package com.playchess2earn.chess.shared.util

import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock


class ClientIpUtilTest {

    private fun request(forwardedFor: String?, remoteAddr: String? = "10.0.0.1"): HttpServletRequest {
        val request = mock(HttpServletRequest::class.java)

        given(request.getHeader("X-Forwarded-For")).willReturn(forwardedFor)
        given(request.remoteAddr).willReturn(remoteAddr)

        return request
    }

    @Test
    fun `takes the first hop of a multi-hop chain`() {
        assertThat(ClientIpUtil.resolve(request("203.0.113.7, 70.41.3.18, 150.172.238.178")))
            .isEqualTo("203.0.113.7")
    }

    @Test
    fun `trims surrounding whitespace`() {
        assertThat(ClientIpUtil.resolve(request("  203.0.113.7 , 70.41.3.18"))).isEqualTo("203.0.113.7")
    }

    @Test
    fun `falls back to the socket address when the header is absent or blank`() {
        assertThat(ClientIpUtil.resolve(request(null))).isEqualTo("10.0.0.1")
        assertThat(ClientIpUtil.resolve(request(""))).isEqualTo("10.0.0.1")
        assertThat(ClientIpUtil.resolve(request("   "))).isEqualTo("10.0.0.1")
    }

    /** `auth_sessions.ip_address` is varchar(45); an over-long header must not blow it. */
    @Test
    fun `truncates to the column width`() {
        assertThat(ClientIpUtil.resolve(request("x".repeat(80)))).hasSize(45)
    }

    @Test
    fun `no header and no socket address is null, not an exception`() {
        assertThat(ClientIpUtil.resolve(request(null, remoteAddr = null))).isNull()
    }
}
