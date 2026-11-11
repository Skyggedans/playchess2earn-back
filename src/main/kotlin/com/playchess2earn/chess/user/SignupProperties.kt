package com.playchess2earn.chess.user

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * How an account comes into being (EG-726).
 *
 * [emailConfirmationRequired] is true everywhere that has real players: a new
 * account cannot sign in until the link in its mail is followed. Off, an
 * account is confirmed as it is created and no link is sent, which is for a
 * stand being tested by hand and for nothing else.
 */
@ConfigurationProperties(prefix = "auth")
data class SignupProperties(
    val emailConfirmationRequired: Boolean = true,
)
