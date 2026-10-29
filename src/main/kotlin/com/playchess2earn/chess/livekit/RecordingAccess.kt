package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.UserRole
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

/**
 * Who may open a game's recording (EG-639): an administrator, or a reviewer
 * seated on the panel of an open tribunal case about that game and round.
 *
 * A recording carries both players' cameras and, with Full capture, their
 * screens — other tabs, notifications, messages. Being a moderator is not
 * enough: the role is self-serve. Playing the game is not enough either: the
 * footage is of the opponent too. Which panel sits on which case is the
 * tribunal's to say, through [RecordingReviewPort]; a resolved case opens
 * nothing, not even to the panel that decided it.
 */
@Component
class RecordingAccess(
    private val review: RecordingReviewPort,
) {
    /**
     * Refuses with 403 unless [viewer] may watch round [roundNumber] of
     * [gameId]. Call it before reading the recording row, so a refused caller
     * is not told whether one exists.
     */
    fun requireMayView(
        viewer: UserPrincipal,
        gameId: String,
        roundNumber: Int,
    ) {
        if (UserRole.ADMIN in viewer.user.roles) return

        if (!review.sitsOnOpenPanel(viewer.user.nickname, gameId, roundNumber)) {
            throw LiveKitException(HttpStatus.FORBIDDEN, "Recordings are open only to the panel reviewing this game")
        }
    }
}
