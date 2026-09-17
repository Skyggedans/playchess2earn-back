package com.playchess2earn.chess.clienterror

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.io.IOException

/**
 * The one cap on a JSON body: nothing else bounds a `@RequestBody`, and prod
 * exits on OutOfMemoryError, so an anonymous 20 MB stack trace is a replica
 * down. A declared length is refused before a byte is read; an undeclared
 * (chunked) one is read through a stream that gives up past the limit.
 */
class ClientErrorBodyLimitFilterTest {
    private val filter = ClientErrorBodyLimitFilter(ClientErrorProperties(maxBodyBytes = 1024))
    private val chain = mock(FilterChain::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** [declared] false mimics chunked transfer: a body with no Content-Length. */
    private fun request(
        method: String = "POST",
        uri: String = "/client-errors",
        body: ByteArray = "{}".toByteArray(),
        declared: Boolean = true,
    ): HttpServletRequest {
        val request = MockHttpServletRequest(method, uri).apply { setContent(body) }

        if (declared) return request

        return object : HttpServletRequestWrapper(request) {
            override fun getContentLength(): Int = -1

            override fun getContentLengthLong(): Long = -1
        }
    }

    private fun passedRequest(): HttpServletRequest {
        val captor = ArgumentCaptor.forClass(HttpServletRequest::class.java)

        verify(chain).doFilter(nn(captor.capture()), nn(any()))

        return captor.value
    }

    @Test
    fun `a declared oversize body is refused with 413 before it is read`() {
        val response = MockHttpServletResponse()

        filter.doFilter(request(body = ByteArray(100 * 1024)), response, chain)

        assertThat(response.status).isEqualTo(413)
        verify(chain, never()).doFilter(nn(any()), nn(any()))
    }

    @Test
    fun `a body inside the limit passes through intact`() {
        val response = MockHttpServletResponse()
        val body = """{"reports":[]}""".toByteArray()

        filter.doFilter(request(body = body), response, chain)

        assertThat(response.status).isEqualTo(200)
        assertThat(passedRequest().inputStream.readAllBytes()).isEqualTo(body)
    }

    @Test
    fun `an undeclared body is cut off past the limit`() {
        // Chunked transfer has no Content-Length, so the only place to stop
        // it is the stream Jackson reads from.
        val body = ByteArray(2048) { 'x'.code.toByte() }

        filter.doFilter(request(body = body, declared = false), MockHttpServletResponse(), chain)

        val stream = passedRequest().inputStream

        assertThatThrownBy { stream.readAllBytes() }.isInstanceOf(IOException::class.java)
    }

    @Test
    fun `an undeclared body inside the limit is read to the end`() {
        val body = ByteArray(1024) { 'x'.code.toByte() }

        filter.doFilter(request(body = body, declared = false), MockHttpServletResponse(), chain)

        assertThat(passedRequest().inputStream.readAllBytes()).isEqualTo(body)
    }

    @Test
    fun `another path is untouched, however large`() {
        val request = request(uri = "/user/avatar", body = ByteArray(4096))

        filter.doFilter(request, MockHttpServletResponse(), chain)

        assertThat(passedRequest()).isSameAs(request)
    }

    @ParameterizedTest
    @ValueSource(strings = ["/client%2Derrors", "/%63lient-errors"])
    fun `a spelling the router decodes to the path is capped just the same`(uri: String) {
        // Security and MVC match the decoded path, so this spelling is still
        // permitAll and still reaches the controller. A cap keyed on the raw
        // URI would wave it through unread — the one hole the filter exists
        // to close.
        val response = MockHttpServletResponse()

        filter.doFilter(request(uri = uri, body = ByteArray(100 * 1024)), response, chain)

        assertThat(response.status).isEqualTo(413)
        verify(chain, never()).doFilter(nn(any()), nn(any()))
    }

    @Test
    fun `a GET on the path is untouched`() {
        val request = request(method = "GET", body = ByteArray(0))

        filter.doFilter(request, MockHttpServletResponse(), chain)

        assertThat(passedRequest()).isSameAs(request)
    }
}
