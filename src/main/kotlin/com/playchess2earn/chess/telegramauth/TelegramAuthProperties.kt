package com.playchess2earn.chess.telegramauth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Telegram Mini App sign-in (EG-848).
 *
 * [botToken] belongs to the Mini App bot (@playinchess_app), NOT the alert bot
 * Alertmanager posts through. It is the key `initData` is signed with, so it is
 * a secret; blank turns the endpoint off.
 */
@ConfigurationProperties("telegram-miniapp")
data class TelegramAuthProperties(
    val botToken: String = "",
    /** How old `initData` may be. Telegram re-signs it on every launch. */
    val maxAge: Duration = Duration.ofHours(24),
    /**
     * The mailbox domain a Telegram account gets a synthetic address at, for
     * the same reason as `WalletAuthProperties.syntheticEmailDomain`: the JWT
     * subject is the e-mail. `.invalid` can never route or collide.
     */
    val syntheticEmailDomain: String = "telegram.playinchess.invalid",
) {
    val enabled: Boolean get() = botToken.isNotBlank()
}
