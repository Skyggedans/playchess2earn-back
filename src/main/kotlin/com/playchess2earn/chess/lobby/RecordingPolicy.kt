package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * When a game must be recorded.
 *
 * Lives in `lobby` rather than with the rest of the fair-play code because
 * `fairplay` already reads lobby data — a dependency the other way would close a
 * cycle. The rule is small enough that this costs nothing.
 */
@ConfigurationProperties(prefix = "lobby.recording")
data class RecordingProperties(
    /**
     * Off leaves recording a free choice at any stake, and off is how it ships:
     * the owner's decision (EG-639) is that the creator picks Off or Full
     * whatever the stake. The rule is kept rather than deleted to see whether
     * players ask for it back; `LOBBY_RECORDING_ENFORCE=true` turns it on.
     */
    val enforceForStakes: Boolean = false,
    /**
     * Stake above which recording stops being optional.
     *
     * Zero means every staked game. The threshold exists so the rule can be
     * relaxed later without a deploy, not because a small stake is safe.
     */
    val requiredAboveStake: BigDecimal = BigDecimal.ZERO,
    /**
     * Whether a Full seat that declared nothing (no `screenCapable`) is held to
     * camera and microphone (GR-PRES-17, EG-639).
     *
     * Off until the client that declares is deployed: the client in production
     * sends nothing, and nobody may be forfeited for a source their client
     * cannot publish. Once on, leaving the field out is no way around the rule.
     * `LOBBY_RECORDING_ENFORCE_UNDECLARED=true` turns it on.
     */
    val enforceUndeclared: Boolean = false,
)

/**
 * Refuses to set up a staked game nobody can look at afterwards.
 *
 * A camera is the only thing on this platform that sees the room the player is
 * actually sitting in, which makes it the one measure aimed at the threat the
 * move data cannot reach: a person reading an engine off a second screen. Left
 * optional, it is precisely the players worth recording who decline.
 *
 * Rejects rather than silently coercing. Quietly turning a player's camera on
 * because they staked money is not a thing to do without telling them, and the
 * client hides the choice for staked games so an honest client never sees this.
 */
@Component
class RecordingPolicy(
    private val properties: RecordingProperties,
    private val antiCheat: AntiCheatProperties,
) {
    fun isRequiredFor(bet: BigDecimal): Boolean = antiCheat.enabled && properties.enforceForStakes && bet > properties.requiredAboveStake

    fun requireRecordingFor(
        bet: BigDecimal,
        isRecordable: Boolean,
    ) {
        if (!isRequiredFor(bet)) return
        if (isRecordable) return

        throw ApiException(
            HttpStatus.BAD_REQUEST,
            "Games played for a stake must be recorded",
        )
    }
}
