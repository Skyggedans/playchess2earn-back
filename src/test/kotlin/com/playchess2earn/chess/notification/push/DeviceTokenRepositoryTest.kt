package com.playchess2earn.chess.notification.push

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.acceptedLength
import com.playchess2earn.chess.notification.push.dto.DeviceRegistrationDto
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * A push token is stored as long as registration accepts it, against Postgres
 * (EG-500).
 *
 * The token is opaque — its length is the push provider's, not ours — and V25
 * gave it 512 characters, which `ddl-auto: update` then narrowed to the
 * varchar(255) an unqualified String gets. A longer token failed the
 * registration, and the device silently got no push at all.
 */
class DeviceTokenRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var devices: DeviceTokenRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Test
    fun `a token as long as registration accepts is stored whole`() {
        val accepted = acceptedLength(DeviceRegistrationDto::class, "token")
        val token = "fcm:APA91b".padEnd(accepted, 'Q')

        val id = devices.save(DeviceToken(userId = 7, token = token, platform = DevicePlatform.WEB)).id!!

        entityManager.flush()
        entityManager.clear()

        assertThat(devices.findById(id).get().token).isEqualTo(token).hasSizeGreaterThan(255)
    }
}
