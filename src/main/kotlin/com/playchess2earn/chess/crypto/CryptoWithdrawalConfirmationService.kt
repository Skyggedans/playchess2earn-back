package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalCodeDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.User
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Date

/**
 * The six digits that stand between a session and somebody's money.
 *
 * The code is bound to the exact withdrawal it was issued for. Without that
 * binding it would only prove "somebody with this inbox approved *a*
 * withdrawal", which a hostile client turns into: ask for a code on $10 to the
 * user's own known address, let them read an e-mail saying "$10 to TQ…abcd",
 * collect the six digits, and submit $900 to an address of your choosing. The
 * binding is what makes quoting the amount and the destination in that e-mail
 * mean something rather than decorate it.
 *
 * A separate bean from [CryptoWithdrawalService] on purpose, and not only for
 * the transaction boundary below: the withdrawal service must be able to call
 * this without this calling back, or the context will not start.
 */
@Service
class CryptoWithdrawalConfirmationService(
    private val repository: CryptoWithdrawalConfirmationRepository,
    private val cryptoProperties: CryptoProperties,
    private val passwordEncoder: PasswordEncoder,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * Issues a code for one exact withdrawal and e-mails it.
     *
     * Any live challenge is consumed first: asking again means the earlier code
     * is no longer what the user is looking at, and leaving it usable would
     * widen the window for no benefit.
     */
    @Transactional
    fun issue(user: User, dto: CryptoWithdrawalRequestDto): CryptoWithdrawalCodeDto {
        val config = cryptoProperties.withdrawal.confirmation
        val now = Date()

        repository.findFirstByUserIdOrderByCreatedAtDescIdDesc(user.id!!)?.createdAt?.let { last ->
            if (now.time - last.time < config.resendCooldown.toMillis()) {
                throw throttled()
            }
        }

        val since = Date(now.time - HOUR_MILLIS)

        if (repository.countByUserIdAndCreatedAtAfter(user.id!!, since) >= config.maxPerHour) {
            throw throttled()
        }

        repository.findFirstByUserIdAndConsumedAtIsNull(user.id!!)?.let {
            repository.save(it.copy(consumedAt = now))
        }

        val code = randomCode(config.codeLength)
        val expiresAt = Date(now.time + config.ttl.toMillis())

        repository.save(
            CryptoWithdrawalConfirmation(
                user = user,
                codeHash = passwordEncoder.encode(code),
                requestHash = requestHash(dto),
                amountUsd = dto.amount,
                expiresAt = expiresAt,
            ),
        )

        // After the row commits, the way registration and password reset already
        // do it. Delivery is best-effort: a send failure is invisible here and
        // the user asks for another code.
        eventPublisher.publishEvent(
            SendEmailEvent(
                EmailDto(
                    recipient = user.email,
                    subject = "Confirm your withdrawal",
                    templateName = "withdrawal-code",
                    variables =
                        mapOf(
                            "code" to code,
                            "amountUsd" to dto.amount.toPlainString(),
                            "maskedAddress" to mask(dto.toAddress),
                            "expiresInMinutes" to config.ttl.toMinutes(),
                        ),
                ),
            ),
        )

        return CryptoWithdrawalCodeDto(
            sentTo = maskEmail(user.email),
            expiresAt = expiresAt.time,
            resendAvailableAt = now.time + config.resendCooldown.toMillis(),
            codeLength = config.codeLength,
            attemptsAllowed = config.maxAttempts,
        )
    }

    /**
     * Spends the code, or refuses.
     *
     * REQUIRES_NEW **and** noRollbackFor, and it needs both.
     *
     * REQUIRES_NEW alone is not enough, and this was a live bug: the increment
     * is written and then this method throws, so without noRollbackFor the new
     * transaction rolls back on the way out and takes the counter with it. The
     * attempt limit then silently never works at all, which is the difference
     * between five guesses at a six-digit code and a million. A unit test over a
     * mocked repository cannot see this — it sees `save` called — so the proof
     * is `CryptoWithdrawalConfirmationIntegrationTest`, against a real
     * transaction manager.
     *
     * The consequence, stated rather than hidden: a code is spent even if the
     * withdrawal afterwards fails on funds. It is called after the refusals the
     * quote already reports, so the ordinary failures never burn one.
     */
    @Transactional(
        propagation = Propagation.REQUIRES_NEW,
        noRollbackFor = [CodedApiException::class],
    )
    fun verifyAndConsume(user: User, dto: CryptoWithdrawalRequestDto, code: String?) {
        val config = cryptoProperties.withdrawal.confirmation

        if (code.isNullOrBlank()) {
            throw CodedApiException(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.WITHDRAWAL_CODE_REQUIRED,
                "Confirm this withdrawal with the code we e-mailed you",
            )
        }

        val challenge = repository.findFirstByUserIdAndConsumedAtIsNull(user.id!!) ?: throw invalid()
        val now = Date()

        if (challenge.expiresAt.before(now)) {
            repository.save(challenge.copy(consumedAt = now))

            // Told apart from a wrong code because the ways out differ: an
            // expired one has a one-click remedy and a bogus one does not, so
            // collapsing them would put the wrong screen in front of somebody.
            throw CodedApiException(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.WITHDRAWAL_CODE_EXPIRED,
                "That code has expired — ask for a new one",
            )
        }

        // A code that is right for a different destination is refused as simply
        // wrong. Saying "the code is right but the address changed" is a needless
        // oracle, and the remedy is identical either way.
        val isRight =
            challenge.requestHash == requestHash(dto) &&
                passwordEncoder.matches(code, challenge.codeHash)

        if (!isRight) {
            val attempts = challenge.attempts + 1
            val isSpent = attempts >= config.maxAttempts

            repository.save(challenge.copy(attempts = attempts, consumedAt = if (isSpent) now else null))

            throw invalid()
        }

        repository.save(challenge.copy(consumedAt = now))
    }

    @Transactional
    fun forget(userId: Long) = repository.deleteAllByUserId(userId)

    @Transactional
    fun purgeOlderThan(before: Date): Int = repository.deleteAllCreatedBefore(before)

    /**
     * What the code is good for: this chain, this token, this destination, this
     * amount.
     *
     * The address is normalised so a client that re-derives it between the two
     * calls — Base58 one way, hex the other — is not told its own code is wrong;
     * the amount is normalised so `50.0` and `50.00` are one challenge and not
     * two.
     */
    private fun requestHash(dto: CryptoWithdrawalRequestDto): String {
        val address =
            CryptoAddressNormalizer.normalize(dto.network, dto.toAddress) ?: dto.toAddress.trim()

        val amount = dto.amount.stripTrailingZeros().toPlainString()
        val payload = "${dto.network}|${dto.token}|$address|$amount"

        return MessageDigest
            .getInstance("SHA-256")
            .digest(payload.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun randomCode(length: Int): String =
        (1..length).map { RANDOM.nextInt(10) }.joinToString("")

    private fun invalid() =
        CodedApiException(HttpStatus.BAD_REQUEST, ApiErrorCode.WITHDRAWAL_CODE_INVALID, "That code is not right")

    private fun throttled() =
        CodedApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            ApiErrorCode.WITHDRAWAL_CODE_THROTTLED,
            "Wait a moment before asking for another code",
        )

    /** Enough of the destination to recognise, never enough to reconstruct. */
    private fun mask(address: String): String =
        if (address.length <= 12) address else "${address.take(6)}…${address.takeLast(4)}"

    private fun maskEmail(email: String): String {
        val at = email.indexOf('@')

        if (at <= 0) return "•••"

        val name = email.take(at)
        val head = name.take(2)

        return "$head${"•".repeat(maxOf(name.length - 2, 1))}${email.substring(at)}"
    }

    private companion object {
        val RANDOM = SecureRandom()
        const val HOUR_MILLIS = 60L * 60 * 1000
    }
}
