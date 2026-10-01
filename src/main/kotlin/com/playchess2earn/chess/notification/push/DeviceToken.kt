package com.playchess2earn.chess.notification.push

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.time.Instant


/**
 * A push registration token for one of a user's devices/browsers. Registered by
 * the client after sign-in and removed on sign-out or when the transport reports
 * it stale. A token is globally unique; re-registering the same token just
 * refreshes its owner and [lastSeenAt].
 */
@Entity
@Table(
    name = "device_tokens",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["token"]),
    ],
)
class DeviceToken(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    /** The 512 V25 declared, which `ddl-auto: update` had narrowed to 255 (EG-500). */
    @Column(nullable = false, length = 512)
    val token: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val platform: DevicePlatform,

    @Column(name = "last_seen_at", nullable = false)
    val lastSeenAt: Instant = Instant.now(),
) : AbstractEntity()
