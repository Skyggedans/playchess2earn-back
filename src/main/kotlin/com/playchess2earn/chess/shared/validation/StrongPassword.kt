package com.playchess2earn.chess.shared.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

/**
 * The password policy, enforced on the server.
 *
 * The three criteria are deliberately the SAME three the sign-up form draws a
 * live meter for (`password_strength.dart` on the client): at least 8
 * characters, both letter cases, and a digit or symbol. A server rule the client
 * does not mirror produces a form that rejects on submit for reasons it never
 * showed; a client rule the server does not mirror is not a rule at all.
 *
 * The violation message is the bare key `weak`, because [ControllerAdvice]
 * renders field errors as `"<field>.<message>"` -- so this reaches the client as
 * `password.weak`.
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.TYPE)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [StrongPasswordValidator::class])
annotation class StrongPassword(
    val message: String = "weak",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class StrongPasswordValidator : ConstraintValidator<StrongPassword, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext?,
    ): Boolean {
        // Emptiness is @NotEmpty's job. Reporting it here too would put two
        // errors on one field for one mistake.
        val password = value ?: return true

        if (password.isEmpty()) return true

        return password.length >= MIN_LENGTH &&
            password.any { it.isLowerCase() } &&
            password.any { it.isUpperCase() } &&
            password.any { it.isDigit() || !it.isLetterOrDigit() }
    }

    companion object {
        const val MIN_LENGTH = 8
    }
}
