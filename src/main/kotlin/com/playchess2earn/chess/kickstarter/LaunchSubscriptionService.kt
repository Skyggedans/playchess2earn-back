package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.user.AuthRateLimiter
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Date

/** Budgets the confirmation mails a sign-up sends; throws when over. */
fun interface LaunchSubscriptionLimiter {
    fun check(
        ip: String?,
        email: String,
    )
}

/** The account mails' budget (EG-695) — per address and per sender. */
@Component
class AuthLaunchSubscriptionLimiter(
    private val limiter: AuthRateLimiter,
) : LaunchSubscriptionLimiter {
    override fun check(
        ip: String?,
        email: String,
    ) = limiter.checkMail(ip ?: "unknown", email)
}

/**
 * "Notify me at launch" (EG-874): a sign-up mails a confirmation link, and only
 * a confirmed address is counted or exported for the launch mail.
 *
 * The answer is the same whatever happened — saved, already confirmed, a bot
 * caught by the honeypot — so the form tells nobody whether an address is on
 * the list.
 */
@Service
class LaunchSubscriptionService(
    private val subscriptions: LaunchSubscriptionRepository,
    private val tags: KickstarterRefTagRepository,
    private val limiter: LaunchSubscriptionLimiter,
    private val events: ApplicationEventPublisher,
    @param:Value("\${urls.web-client:https://playinchess.com}")
    private val webClientBaseUrl: String,
) {
    @Transactional
    fun subscribe(
        request: SubscribeRequest,
        ip: String?,
    ) {
        if (!request.website.isNullOrBlank()) return

        val email = request.email.trim().lowercase()
        val existing = subscriptions.findByEmail(email)

        if (existing?.confirmedAt != null) return

        limiter.check(ip, email)

        val tag = request.refTag?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && tags.existsByTag(it) }
        val token = newToken()

        val saved =
            if (existing == null) {
                LaunchSubscription(email = email, refTag = tag, confirmTokenHash = hash(token))
            } else {
                existing.copy(refTag = existing.refTag ?: tag, confirmTokenHash = hash(token))
            }

        val _ = subscriptions.save(saved)

        events.publishEvent(
            SendEmailEvent(
                EmailDto(
                    recipient = email,
                    subject = "Confirm: PlayInChess Board launch alert",
                    templateName = "notification",
                    variables =
                        mapOf(
                            "title" to "One click to confirm",
                            "body" to
                                "Confirm your email and we will tell you the moment the PlayInChess Board goes live on " +
                                "Kickstarter. One mail at launch — nothing else. If you did not ask for this, ignore it.",
                            "ctaLabel" to "Confirm my email",
                            "ctaUrl" to "$webClientBaseUrl/kickstarter?confirm=$token",
                        ),
                ),
            ),
        )
    }

    /** True when [token] confirmed a subscription, now or before. */
    @Transactional
    fun confirm(token: String): Boolean {
        val subscription = subscriptions.findByConfirmTokenHash(hash(token.trim())) ?: return false

        if (subscription.confirmedAt == null) {
            val _ = subscriptions.save(subscription.copy(confirmedAt = Date()))
        }

        return true
    }

    private fun newToken(): String =
        ByteArray(TOKEN_BYTES)
            .also { random.nextBytes(it) }
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun hash(token: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(token.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val TOKEN_BYTES = 32
        val random = SecureRandom()
    }
}
