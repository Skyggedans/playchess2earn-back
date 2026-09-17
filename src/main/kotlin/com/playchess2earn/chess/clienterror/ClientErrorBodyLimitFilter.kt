package com.playchess2earn.chess.clienterror

import jakarta.servlet.FilterChain
import jakarta.servlet.ReadListener
import jakarta.servlet.ServletInputStream
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader

/**
 * Caps the body of `POST /client-errors` before Jackson sees it.
 *
 * Nothing else does. Tomcat's `maxPostSize` covers form posts only, the 8 MB
 * multipart limit covers multipart only, and Jackson's default constraints
 * allow a 20M-character string — so an anonymous batch of twenty 20 MB stack
 * traces would be ~800 MB of heap on a replica that exits on
 * OutOfMemoryError. Bean validation's `@Size` runs after the whole body has
 * been materialised, which is too late.
 *
 * A declared `Content-Length` over the cap answers 413 without reading a
 * byte. A body without one (chunked) is read through a stream that throws
 * once the cap is passed; Jackson surfaces that as an unreadable message, a
 * 400, and the client swallows either. What matters is that the bytes were
 * never held.
 *
 * The path is matched the way the security rule and the controller mapping
 * match it — on the decoded segments — and not on the raw request URI. The
 * two disagree on `/client%2Derrors`: the router decodes it and lets it
 * through to the controller, while a raw comparison would not recognise it
 * and would let the body past the cap unread.
 */
@Component
class ClientErrorBodyLimitFilter(
    private val props: ClientErrorProperties,
) : OncePerRequestFilter() {
    private val ownPath = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, PATH)

    override fun shouldNotFilter(request: HttpServletRequest): Boolean = !ownPath.matches(request)

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        if (request.contentLengthLong > props.maxBodyBytes) {
            response.sendError(HttpStatus.PAYLOAD_TOO_LARGE.value(), "Report batch exceeds ${props.maxBodyBytes} bytes")

            return
        }

        filterChain.doFilter(BoundedRequest(request, props.maxBodyBytes.toLong()), response)
    }

    /** The same request, with a body that gives up past [limit] bytes. */
    private class BoundedRequest(
        request: HttpServletRequest,
        private val limit: Long,
    ) : HttpServletRequestWrapper(request) {
        override fun getInputStream(): ServletInputStream = BoundedInputStream(super.getInputStream(), limit)

        override fun getReader(): BufferedReader = BufferedReader(InputStreamReader(inputStream, characterEncoding ?: "UTF-8"))
    }

    private class BoundedInputStream(
        private val delegate: ServletInputStream,
        private val limit: Long,
    ) : ServletInputStream() {
        private var consumed = 0L

        override fun read(): Int = delegate.read().also { if (it >= 0) count(1) }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = delegate.read(b, off, len).also { if (it > 0) count(it) }

        private fun count(bytes: Int) {
            consumed += bytes

            if (consumed > limit) throw IOException("Request body exceeds $limit bytes")
        }

        override fun isFinished(): Boolean = delegate.isFinished

        override fun isReady(): Boolean = delegate.isReady

        override fun setReadListener(listener: ReadListener) = delegate.setReadListener(listener)

        override fun available(): Int = delegate.available()

        override fun close() = delegate.close()
    }

    companion object {
        const val PATH = "/client-errors"
    }
}
