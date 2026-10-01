package com.playchess2earn.chess

import com.playchess2earn.chess.chat.ChatReport
import com.playchess2earn.chess.chat.dto.ChatReportCreateDto
import com.playchess2earn.chess.complaint.Complaint
import com.playchess2earn.chess.complaint.dto.ComplaintCreateDto
import com.playchess2earn.chess.crypto.CryptoAutoWithdrawal
import com.playchess2earn.chess.crypto.CryptoWithdrawal
import com.playchess2earn.chess.crypto.dto.CryptoAutoWithdrawalRequestDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRejectDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.geo.GeoWaitlistEntry
import com.playchess2earn.chess.geo.dto.GeoNotifyDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.maintenance.MaintenanceWindow
import com.playchess2earn.chess.maintenance.dto.OpenMaintenanceRequest
import com.playchess2earn.chess.notification.push.DeviceToken
import com.playchess2earn.chess.notification.push.dto.DeviceRegistrationDto
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.dto.UserSettingsDto
import com.playchess2earn.chess.tournament.Tournament
import com.playchess2earn.chess.tournament.dto.TournamentCreateDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.dto.UserCreateDto
import com.playchess2earn.chess.user.dto.UserUpdateDto
import jakarta.persistence.Column
import jakarta.validation.Valid
import jakarta.validation.Validation
import jakarta.validation.constraints.Size
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import kotlin.reflect.KClass

/**
 * Every free-text field the API takes is refused past what its column holds
 * (EG-500).
 *
 * The failure this replaces: a value longer than its column reached the
 * insert, the insert failed with "value too long for type character
 * varying(255)", and the advice that catches it answered 409 "That value is
 * already taken" — about a bio, a name, a dispute, a withdrawal address. Each
 * field below has a `@field:Size` the validator enforces (a constraint in any
 * other position is silently ignored), a limit no larger than the column it is
 * stored in, and every endpoint that takes its DTO validates it.
 */
class TextLimitsTest {
    private val validator = Validation.buildDefaultValidatorFactory().validator

    /** [dto].[property] is stored in [entity].[field]; [sample] makes a valid value of a given length. */
    class Limit(
        val dto: KClass<*>,
        val property: String,
        val entity: KClass<*>,
        val field: String,
        val sample: (Int) -> String = { "x".repeat(it) },
    ) {
        override fun toString() = "${dto.simpleName}.$property"
    }

    private fun capacity(limit: Limit): Int {
        val column =
            limit.entity.java
                .getDeclaredField(limit.field)
                .getAnnotation(Column::class.java)

        return if (column?.columnDefinition.equals("text", ignoreCase = true)) Int.MAX_VALUE else column?.length ?: 255
    }

    private fun sizeViolations(
        limit: Limit,
        value: String,
    ) = validator
        .validateValue(limit.dto.java, limit.property, value)
        .filter { it.constraintDescriptor.annotation is Size }

    @ParameterizedTest(name = "{0}")
    @MethodSource("limits")
    fun `a field takes what its column holds and is refused past it`(limit: Limit) {
        val accepted = acceptedLength(limit.dto, limit.property)

        assertThat(accepted).describedAs("the limit fits ${limit.entity.simpleName}.${limit.field}").isLessThanOrEqualTo(capacity(limit))
        assertThat(sizeViolations(limit, limit.sample(accepted))).isEmpty()
        assertThat(sizeViolations(limit, limit.sample(accepted + 1))).isNotEmpty()
    }

    @Test
    fun `every endpoint that takes one of these DTOs validates it`() {
        // `dto: @Valid T` compiles and does nothing: the annotation lands on the
        // type, where Spring never looks. Only a parameter annotation counts.
        val dtos = limits().map { it.dto.java }.toSet()
        val scanner =
            ClassPathScanningCandidateComponentProvider(false).apply {
                addIncludeFilter(AnnotationTypeFilter(RestController::class.java))
            }
        val unvalidated = mutableListOf<String>()
        var bodies = 0

        for (controller in scanner.findCandidateComponents("com.playchess2earn.chess").map { Class.forName(it.beanClassName) }) {
            for (method in controller.declaredMethods) {
                method.parameters.forEachIndexed { i, parameter ->
                    val annotations = method.parameterAnnotations[i]

                    if (parameter.type in dtos && annotations.any { it is RequestBody }) {
                        bodies++

                        if (annotations.none { it is Valid }) unvalidated += "${controller.simpleName}.${method.name}"
                    }
                }
            }
        }

        assertThat(bodies).isGreaterThanOrEqualTo(dtos.size)
        assertThat(unvalidated).isEmpty()
    }

    companion object {
        /** A deliverable-looking address of exactly [length] characters: 64 before the @, labels of at most 63. */
        private fun email(length: Int): String {
            val local = "a".repeat(64)
            val labels = mutableListOf("com")
            var room = length - local.length - 1 - "com".length

            while (room > 0) {
                val label = minOf(63, room - 1)

                labels.add(0, "b".repeat(label))
                room -= label + 1
            }

            return "$local@${labels.joinToString(".")}".also { check(it.length == length) }
        }

        @JvmStatic
        fun limits() =
            listOf(
                Limit(UserUpdateDto::class, "bio", User::class, "bio"),
                Limit(UserUpdateDto::class, "firstName", User::class, "firstName"),
                Limit(UserUpdateDto::class, "lastName", User::class, "lastName"),
                Limit(UserUpdateDto::class, "country", User::class, "country"),
                Limit(UserCreateDto::class, "email", User::class, "email", ::email),
                Limit(GeoNotifyDto::class, "email", GeoWaitlistEntry::class, "email", ::email),
                Limit(UserSettingsDto::class, "pieceSet", UserSettings::class, "pieceSet"),
                Limit(UserSettingsDto::class, "boardTheme", UserSettings::class, "boardTheme"),
                Limit(DeviceRegistrationDto::class, "token", DeviceToken::class, "token"),
                Limit(ComplaintCreateDto::class, "reason", Complaint::class, "reason"),
                Limit(ChatReportCreateDto::class, "reason", ChatReport::class, "reason"),
                Limit(OpenMaintenanceRequest::class, "note", MaintenanceWindow::class, "note"),
                Limit(CryptoWithdrawalRequestDto::class, "toAddress", CryptoWithdrawal::class, "toAddress"),
                Limit(CryptoAutoWithdrawalRequestDto::class, "toAddress", CryptoAutoWithdrawal::class, "toAddress"),
                Limit(CryptoWithdrawalRejectDto::class, "reason", CryptoWithdrawal::class, "rejectionReason"),
                Limit(TournamentCreateDto::class, "sponsorName", Tournament::class, "sponsorName"),
                Limit(TournamentCreateDto::class, "sponsorLogoUrl", Tournament::class, "sponsorLogoUrl"),
                Limit(LobbyGameCreateDto::class, "nicknameToChallenge", LobbyGame::class, "nicknameToChallenge"),
            )
    }
}
