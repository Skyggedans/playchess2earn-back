package com.playchess2earn.chess.shared.validation

import com.playchess2earn.chess.user.dto.UserCreateDto
import jakarta.validation.Validation
import jakarta.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource


class StrongPasswordValidatorTest {

    private val validator = StrongPasswordValidator()

    @ParameterizedTest
    @ValueSource(strings = ["Str0ngPass", "aB3aaaaa", "Passw0rd!", "abcdEFG#"])
    fun `accepts a password meeting all three criteria`(password: String) {
        assertThat(validator.isValid(password, null)).isTrue()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Ab3xyz",      // too short
            "str0ngpass",  // no upper case
            "STR0NGPASS",  // no lower case
            "StrongPass",  // no digit or symbol
        ],
    )
    fun `rejects a password missing any one criterion`(password: String) {
        assertThat(validator.isValid(password, null)).isFalse()
    }

    @Test
    fun `leaves emptiness to NotEmpty rather than reporting one mistake twice`() {
        assertThat(validator.isValid(null, null)).isTrue()
        assertThat(validator.isValid("", null)).isTrue()
    }

    /**
     * The regression test for the real defect. `@Valid` was written in Kotlin's
     * type position (`dto: @Valid UserCreateDto`), which compiles to a TYPE
     * annotation that Spring's `MethodParameter.getParameterAnnotations()` never
     * sees -- so not one constraint on this DTO ran. This asserts the constraints
     * are wired to the DTO at all; the parameter-position fix is what makes the
     * controller actually invoke them.
     */
    @Test
    fun `the sign-up DTO carries the password policy`() {
        val jakartaValidator: Validator = Validation.buildDefaultValidatorFactory().validator

        val violations = jakartaValidator.validate(
            UserCreateDto(email = "alex@x.com", nickname = "alex", password = "weak"),
        )

        assertThat(violations).anyMatch { it.propertyPath.toString() == "password" && it.message == "weak" }
    }

    @Test
    fun `a strong password raises no violation on the sign-up DTO`() {
        val jakartaValidator: Validator = Validation.buildDefaultValidatorFactory().validator

        val violations = jakartaValidator.validate(
            UserCreateDto(email = "alex@x.com", nickname = "alex", password = "Str0ngPass"),
        )

        assertThat(violations).isEmpty()
    }
}
