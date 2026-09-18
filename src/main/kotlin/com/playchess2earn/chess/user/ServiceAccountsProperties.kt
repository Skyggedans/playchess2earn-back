package com.playchess2earn.chess.user

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * The accounts the platform runs for itself — today the deploy canary's two
 * players, which play a scripted game against each other after every
 * release (`scripts/canary.sh`).
 *
 * One entry per account, `email:password`, comma-separated in
 * `SERVICE_ACCOUNTS`; the nickname is the e-mail's local part. The first
 * colon splits, so a password may contain colons but an e-mail may not
 * contain a comma. Empty by default: a stack without the variable has no
 * service accounts and the canary skips itself.
 */
@ConfigurationProperties(prefix = "service-accounts")
data class ServiceAccountsProperties(
    val accounts: List<String> = emptyList(),
)
