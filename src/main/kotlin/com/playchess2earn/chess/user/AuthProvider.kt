package com.playchess2earn.chess.user


enum class AuthProvider {
    LOCAL,
    GOOGLE,
    FACEBOOK,

    /**
     * Signed up by proving control of an Ethereum address (EIP-4361).
     *
     * NB: `users.provider` is `@Enumerated(STRING)` and Hibernate emits a CHECK
     * constraint that `ddl-auto: update` never widens, so adding a value here
     * needs a Flyway migration too -- see V77.
     */
    WALLET,

    /**
     * Signed up inside the Telegram Mini App, by `initData` the bot token
     * signed (EG-848). Free play only; widened in V171.
     */
    TELEGRAM,
}
