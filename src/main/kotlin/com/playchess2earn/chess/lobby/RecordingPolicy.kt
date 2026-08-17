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
    /** Off leaves the pre-existing behaviour, where recording is a free choice. */
    val enforceForStakes: Boolean = true,
    /**
     * Stake above which recording stops being optional.
     *
     * Zero means every staked game. The threshold exists so the rule can be
     * relaxed later without a deploy, not because a small stake is safe.
     */
    val requiredAboveStake: BigDecimal = BigDecimal.ZERO,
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
