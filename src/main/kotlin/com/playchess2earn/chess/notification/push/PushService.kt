package com.playchess2earn.chess.notification.push

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient


/**
 * Device push via a standalone [gorush](https://github.com/appleboy/gorush)
 * service, which fans out to FCM (Android/web/iOS-via-FCM) and, if configured,
 * APNs. STOMP already delivers to a foregrounded client; this reaches
 * backgrounded/closed apps. Fail-soft: a gorush outage must never break the
 * notification transaction. Nothing is sent when `gorush.url` is unset
 * (local/dev) or the recipient has no registered devices.
 *
 * Two steps (EG-544): [prepare] reads the devices inside the caller's
 * transaction, [send] posts once it has committed. A push cannot be taken
 * back, so one sent from inside a transaction that then rolled back stayed
 * sent, and the retry pushed again.
 */
@Service
class PushService(
    private val deviceTokenRepository: DeviceTokenRepository,
    private val objectMapper: ObjectMapper,
    @param:Value("\${gorush.url:}")
    private val gorushUrl: String,
) {
    private val log = LoggerFactory.getLogger(PushService::class.java)
    private val restClient = RestClient.create()

    /** The push [send] will make to [userId], or null when there is none to make. */
    fun prepare(userId: Long, notification: StompNotificationDto, title: String, body: String): Push? {
        if (gorushUrl.isBlank()) {
            return null
        }

        val tokens = deviceTokenRepository.findByUserId(userId)

        if (tokens.isEmpty()) {
            return null
        }

        // FCM data values must be strings, and the payload has nested objects
        // (fromUser, lobbyGame) — so ship the whole StompNotificationDto as one
        // JSON string the client parses with its existing notification parser.
        val data = mapOf("notification" to objectMapper.writeValueAsString(notification))

        val messages = tokens
            .groupBy { it.platform.gorushCode }
            .map { (platformCode, group) ->
                GorushMessage(
                    tokens = group.map(DeviceToken::token),
                    platform = platformCode,
                    title = title,
                    message = body,
                    data = data,
                )
            }

        return Push(userId, GorushRequest(messages))
    }

    /** Posts [push] to gorush. A failure is logged, never thrown. */
    fun send(push: Push) {
        try {
            restClient.post()
                .uri("$gorushUrl/api/push")
                .contentType(MediaType.APPLICATION_JSON)
                .body(push.request)
                .retrieve()
                .toBodilessEntity()
        } catch (e: Exception) {
            log.warn("gorush push failed for user {}: {}", push.userId, e.message)
        }
    }

    /** One push to every device of [userId]. */
    class Push internal constructor(
        val userId: Long,
        internal val request: GorushRequest,
    )

    internal data class GorushRequest(val notifications: List<GorushMessage>)

    internal data class GorushMessage(
        val tokens: List<String>,
        val platform: Int,
        val title: String,
        val message: String,
        val data: Map<String, String>,
    )
}
