package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.clienterror.dto.ClientErrorBatchDto
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.util.ClientIpUtil
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/**
 * Where the Flutter client posts the errors it caught.
 *
 * Anonymous by design and always 204: a report is fire-and-forget, and the
 * client must never learn anything that would make it retry, refresh a token
 * or raise the maintenance wall on its own account. An expired bearer token
 * simply makes the caller anonymous here rather than a 401, which is why the
 * client can send one at all.
 */
@RestController
@RequestMapping("/client-errors")
class ClientErrorController(
    private val clientErrorService: ClientErrorService,
    private val beaconParser: ClientErrorBeaconParser,
) {
    /**
     * Records a batch. [authentication] is null for an anonymous caller, and
     * the principal — never the body — is the only identity that is kept.
     */
    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun report(
        @Valid @RequestBody body: ClientErrorBatchDto,
        authentication: Authentication?,
        request: HttpServletRequest,
    ) {
        record(body, authentication, request)
    }

    /**
     * The same batch from a page that is going away.
     *
     * `navigator.sendBeacon` is the only send that survives a reload, and it
     * has to be a simple request to go out at all — hence `text/plain` and
     * [ClientErrorBeaconParser] rather than a second content type on the
     * annotated path. A body that cannot be read is dropped: the page that
     * sent it is already gone, and it carries no token, so the batch is
     * recorded anonymously.
     */
    @PostMapping(consumes = [MediaType.TEXT_PLAIN_VALUE])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun reportBeacon(
        @RequestBody body: String,
        authentication: Authentication?,
        request: HttpServletRequest,
    ) {
        val batch = beaconParser.parse(body) ?: return

        record(batch, authentication, request)
    }

    private fun record(
        body: ClientErrorBatchDto,
        authentication: Authentication?,
        request: HttpServletRequest,
    ) {
        clientErrorService.record(
            body,
            ReportContext(
                userId = (authentication?.principal as? UserPrincipal)?.id,
                ip = ClientIpUtil.resolve(request),
                userAgent = request.getHeader("User-Agent")?.take(MAX_USER_AGENT),
            ),
        )
    }

    private companion object {
        /** The column is `VARCHAR(255)` — see the entity on why the width is spelled out. */
        const val MAX_USER_AGENT = 255
    }
}
