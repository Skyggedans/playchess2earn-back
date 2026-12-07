package com.playchess2earn.chess.kickstarter

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.Temporal
import jakarta.persistence.TemporalType
import jakarta.persistence.UniqueConstraint
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.Date

/**
 * A "Notify me at launch" sign-up for the Kickstarter campaign (EG-874).
 *
 * [refTag] is the first tag the subscriber arrived with and never changes once
 * set: the creator who sent them first is the one credited. Only the SHA-256
 * of the confirmation token is stored, so a database read cannot confirm
 * anybody; the subscription counts — and is exported for the launch mail —
 * only once [confirmedAt] is set.
 */
@Entity
@Table(
    name = "kickstarter_launch_subscriptions",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_launch_subscriptions_email", columnNames = ["email"])],
    indexes = [
        Index(name = "idx_kickstarter_launch_subscriptions_token", columnList = "confirm_token_hash"),
        Index(name = "idx_kickstarter_launch_subscriptions_tag", columnList = "ref_tag"),
    ],
)
class LaunchSubscription(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    /** Trimmed and lowercased. */
    @Column(nullable = false, length = 254)
    val email: String,
    @Column(name = "ref_tag", length = 64)
    val refTag: String? = null,
    @Column(name = "confirm_token_hash", nullable = false, length = 64)
    val confirmTokenHash: String,
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "confirmed_at")
    val confirmedAt: Date? = null,
) : AbstractEntity()

fun LaunchSubscription.copy(
    refTag: String? = this.refTag,
    confirmTokenHash: String = this.confirmTokenHash,
    confirmedAt: Date? = this.confirmedAt,
): LaunchSubscription =
    LaunchSubscription(
        id = this.id,
        email = this.email,
        refTag = refTag,
        confirmTokenHash = confirmTokenHash,
        confirmedAt = confirmedAt,
    ).apply {
        createdAt = this@copy.createdAt
    }

interface LaunchSubscriptionRepository : JpaRepository<LaunchSubscription, Long> {
    fun findByEmail(email: String): LaunchSubscription?

    fun findByConfirmTokenHash(confirmTokenHash: String): LaunchSubscription?

    fun findAllByConfirmedAtIsNotNullOrderByConfirmedAtAscIdAsc(): List<LaunchSubscription>

    fun countByConfirmedAtIsNotNull(): Long

    @Query(
        "select new com.playchess2earn.chess.kickstarter.TagCount(s.refTag, count(s)) " +
            "from LaunchSubscription s where s.confirmedAt is not null and s.refTag is not null group by s.refTag",
    )
    fun countConfirmedGroupedByTag(): List<TagCount>
}

/**
 * The body of `POST /kickstarter/subscriptions`. [website] is a honeypot: the
 * form hides it from people, so a value there means a bot filled every field.
 */
data class SubscribeRequest(
    @param:JsonProperty("email")
    @field:NotBlank(message = "required")
    @field:Email(message = "email")
    @field:Size(max = 254, message = "length")
    val email: String,
    @param:JsonProperty("refTag")
    @field:Size(max = 64, message = "length")
    val refTag: String? = null,
    @param:JsonProperty("website")
    val website: String? = null,
)

/** The body of `POST /kickstarter/subscriptions/confirm`. */
data class ConfirmSubscriptionRequest(
    @param:JsonProperty("token")
    @field:NotBlank(message = "required")
    @field:Size(max = 128, message = "length")
    val token: String,
)
