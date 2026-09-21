package com.playchess2earn.chess.shared.maintenance

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.isService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor

/**
 * Refuses every request with 503 while maintenance is on.
 *
 * A `HandlerInterceptor` rather than a servlet filter on purpose: this runs
 * inside the `DispatcherServlet`, so the exception reaches
 * [com.playchess2earn.chess.shared.web.ControllerAdvice] and comes out in the
 * same envelope as every other refusal. A filter would have to serialize that
 * JSON by hand and would drift from it.
 *
 * The client branches on [ApiErrorCode.MAINTENANCE] in the body, never on the
 * bare status: 503 is already spoken for elsewhere
 * ([ApiErrorCode.APPEAL_NO_REVIEWERS] is a transient domain refusal, not an
 * outage), and a client that walled itself off on any 503 would break appeals.
 *
 * The security chain runs BEFORE this, so an unauthenticated call to a
 * protected path still answers 401 during maintenance rather than 503. That is
 * harmless — the wall is driven by `/maintenance/status`, which is public.
 */
@Component
class MaintenanceInterceptor(
    private val policy: MaintenancePolicy,
) : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (!policy.isUnderMaintenance()) return true

        if (isExempt(request.requestURI)) return true

        // The deploy canary plays its game behind the wall, before real
        // players are let back in — that is what makes it a canary.
        if (isServiceAccount(SecurityContextHolder.getContext().authentication)) return true

        throw CodedApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            ApiErrorCode.MAINTENANCE,
            "The platform is down for scheduled maintenance",
        )
    }

    /**
     * What stays reachable while the wall is up.
     *
     * The status endpoint above all: refuse that one and the client can never
     * learn WHY it is being refused, which is the whole point of the screen.
     */
    private fun isExempt(uri: String): Boolean =
        uri == STATUS_PATH ||
            uri == ROOT_PATH ||
            uri == ERROR_PATH ||
            uri.startsWith(ACTUATOR_PREFIX) ||
            // Or the wall could never be lowered from outside the box that is
            // holding it up.
            uri.startsWith(ADMIN_PATH) ||
            // The journal of boot-time repairs and the dry run on demand: the
            // look an operator takes behind the wall, before letting players
            // back in. Read-only, ADMIN-only.
            uri.startsWith(BACKFILLS_PATH) ||
            // A crash behind the wall is still a crash somebody should hear
            // about. The client itself withholds the kinds the outage explains
            // (network, realtime); what it does send is the rest.
            uri == CLIENT_ERRORS_PATH

    private fun isServiceAccount(authentication: Authentication?): Boolean =
        (authentication?.principal as? UserPrincipal)?.user?.isService == true

    private companion object {
        const val STATUS_PATH = "/maintenance/status"
        const val ROOT_PATH = "/"
        const val ERROR_PATH = "/error"
        const val ACTUATOR_PREFIX = "/actuator"
        const val ADMIN_PATH = "/admin/maintenance"
        const val BACKFILLS_PATH = "/admin/backfills"
        const val CLIENT_ERRORS_PATH = "/client-errors"
    }
}
