package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.ConversationDto
import com.playchess2earn.chess.chat.dto.ConversationSummaryDto
import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import com.playchess2earn.chess.shared.event.DirectConversationReadEvent
import com.playchess2earn.chess.shared.event.DirectMessageSentEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.privacy.DirectMessageGuard
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.UserMapper
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * Direct messages between two players.
 *
 * The messages are ordinary [ChatMessage] rows of type
 * [ChatMessageType.PRIVATE] in a room keyed `dm:{low}:{high}`, so mutes, flood
 * control, reporting, hide-on-verdict, retention and reply/quote all apply
 * unchanged. Only the inbox — [DirectConversation] — is new.
 *
 * A responsible-gaming break is deliberately NOT checked. `ResponsibleGuard`
 * records that free play keeps working through a timeout, because a
 * self-imposed pause is about money; silencing somebody's social life during
 * one is the opposite of what it is for.
 */
@Service
class DirectMessageService(
    private val conversationRepository: DirectConversationRepository,
    private val chatRepository: ChatRepository,
    private val chatMapper: ChatMapper,
    private val userMapper: UserMapper,
    private val userService: UserService,
    private val userRepository: UserRepository,
    private val accountLockProvider: AccountLockProvider,
    private val directMessageGuard: DirectMessageGuard,
    private val postingGuard: ChatPostingGuard,
    private val limits: ChatLimitsProperties,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * Finds or opens the thread with [withUserId].
     *
     * The unique index over the ordered pair is what makes "one thread per pair"
     * true at a level two simultaneous opens cannot both pass; the retry on a
     * lost race simply reads the winner's row.
     */
    @Transactional
    fun openConversation(authentication: Authentication, withUserId: Long): ConversationDto {
        val me = userService.getAuthenticatedUser(authentication)
        val meId = me.id!!

        requireCanPost(meId, withUserId)

        val other =
            userRepository
                .findById(withUserId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No user with id $withUserId") }

        val low = minOf(meId, withUserId)
        val high = maxOf(meId, withUserId)

        // Insert-if-absent rather than check-then-insert. Two people pressing
        // "Message" at the same instant both find nothing and both insert; the
        // loser's constraint violation would mark the whole transaction
        // rollback-only, so the obvious "catch it and re-select" cannot work —
        // the re-select is inside the poisoned transaction. `ON CONFLICT DO
        // NOTHING` never raises, so there is nothing to recover from.
        conversationRepository.insertIfAbsent(
            low,
            high,
            DirectConversation.roomKeyFor(low, high),
        )

        val conversation =
            conversationRepository.findByLowUserIdAndHighUserId(low, high)
                ?: throw ApiException(HttpStatus.CONFLICT, "Could not open that conversation")

        return ConversationDto(
            id = conversation.id!!,
            otherUser = userMapper.mapToStompDto(other),
            roomKey = conversation.roomKey,
        )
    }

    /**
     * Posts to a thread and delivers it to both sides.
     *
     * Two events, not one: the sender's other tabs are as entitled to the line
     * as the recipient is, and a thread that only updates on the receiving end
     * looks broken to whoever typed it.
     */
    @Transactional
    fun sendDirectMessage(
        authentication: Authentication,
        conversationId: Long,
        content: String,
        replyToId: String? = null,
    ) {
        val me = userService.getAuthenticatedUser(authentication)
        val meId = me.id!!
        val conversation = load(conversationId, meId)
        val recipientId = conversation.otherThan(meId)
        val topic = topicFor(meId, conversationId)

        // Checked on every send, not only at open: a policy can change and
        // people unfriend each other.
        requireCanPost(meId, recipientId, topic)

        val replyTo = resolveReplyTo(replyToId, conversation.roomKey)
        val text = postingGuard.check(meId, content, topic, replyTo)

        // Read BEFORE the insert. Afterwards the message being sent is itself
        // counted, so the answer would be "already unread" every single time
        // and the notification would never fire at all.
        val wasAllRead = unreadFor(conversation, recipientId) == 0L

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.PRIVATE,
                    content = text,
                    lobbyGameId = conversation.roomKey,
                    fromUser = me,
                    toUser = userRepository.findById(recipientId).orElse(null),
                    replyTo = replyTo,
                ),
            )

        val sentAt = saved.createdAt ?: Date()

        conversationRepository.save(
            conversation.copy(
                lastMessageAt = sentAt,
                lastMessagePreview = text.take(PREVIEW_LENGTH),
                // The sender has read what they just wrote.
                lowLastReadAt = if (meId == conversation.lowUserId) sentAt else conversation.lowLastReadAt,
                highLastReadAt = if (meId == conversation.highUserId) sentAt else conversation.highLastReadAt,
            ),
        )

        val payload = listOf(chatMapper.mapToStompDto(saved))

        eventPublisher.publishEvent(
            StompSendToUserEvent(recipientId.toString(), destinationFor(conversationId), payload),
        )
        eventPublisher.publishEvent(
            StompSendToUserEvent(meId.toString(), destinationFor(conversationId), payload),
        )
        eventPublisher.publishEvent(
            DirectMessageSentEvent(
                conversationId = conversationId,
                fromUserId = meId,
                toUserId = recipientId,
                preview = text.take(PREVIEW_LENGTH),
                // True only when the thread went from all-read to has-unread,
                // which is what keeps a ten-message burst to one bell row.
                isFirstUnread = wasAllRead,
            ),
        )
    }

    /** One page of a thread, oldest-first for the client. */
    @Transactional(readOnly = true)
    fun history(
        authentication: Authentication,
        conversationId: Long,
        before: Date?,
    ): List<StompChatMessageDto> {
        val me = userService.getAuthenticatedUser(authentication)
        val conversation = load(conversationId, me.id!!)

        val page =
            if (before == null) {
                chatRepository.findTop50ByLobbyGameIdAndHiddenFalseOrderByCreatedAtDesc(conversation.roomKey)
            } else {
                chatRepository.findTop50ByLobbyGameIdAndHiddenFalseAndCreatedAtBeforeOrderByCreatedAtDesc(
                    conversation.roomKey,
                    before,
                )
            }

        return page
            .take(limits.directPageSize)
            .asReversed()
            .map { chatMapper.mapToStompDto(it) }
    }

    @Transactional(readOnly = true)
    fun inbox(authentication: Authentication): List<ConversationSummaryDto> {
        val me = userService.getAuthenticatedUser(authentication)
        val meId = me.id!!

        return conversationRepository.findAllForUser(meId, inboxPage()).map { conversation ->
            val otherId = conversation.otherThan(meId)

            ConversationSummaryDto(
                id = conversation.id!!,
                otherUser = userRepository.findById(otherId).orElse(null)?.let(userMapper::mapToStompDto),
                lastMessageAt = conversation.lastMessageAt?.time,
                lastMessagePreview = conversation.lastMessagePreview,
                unreadCount = unreadFor(conversation, meId),
            )
        }
    }

    @Transactional(readOnly = true)
    fun unreadCount(authentication: Authentication): Long {
        val me = userService.getAuthenticatedUser(authentication)
        val meId = me.id!!

        return conversationRepository
            .findAllForUser(meId, inboxPage())
            .sumOf { unreadFor(it, meId) }
    }

    /** One write, whatever the thread holds — the high-water mark moves. */
    @Transactional
    fun markRead(authentication: Authentication, conversationId: Long) {
        val me = userService.getAuthenticatedUser(authentication)
        val meId = me.id!!
        val conversation = load(conversationId, meId)
        val now = Date()

        conversationRepository.save(
            conversation.copy(
                lowLastReadAt = if (meId == conversation.lowUserId) now else conversation.lowLastReadAt,
                highLastReadAt = if (meId == conversation.highUserId) now else conversation.highLastReadAt,
            ),
        )

        eventPublisher.publishEvent(DirectConversationReadEvent(conversationId, meId))
    }

    /**
     * How many of the other side's messages this user has not seen.
     *
     * Counted from the messages rather than kept on the row, so a retention
     * sweep that deletes old lines cannot leave a badge counting rows that are
     * gone.
     */
    private fun unreadFor(conversation: DirectConversation, userId: Long): Long {
        val otherId = conversation.otherThan(userId)
        val lastRead = conversation.lastReadFor(userId)

        return if (lastRead == null) {
            chatRepository.countByLobbyGameIdAndHiddenFalseAndFromUserId(conversation.roomKey, otherId)
        } else {
            chatRepository.countByLobbyGameIdAndHiddenFalseAndFromUserIdAndCreatedAtAfter(
                conversation.roomKey,
                otherId,
                lastRead,
            )
        }
    }

    /**
     * Mute, then account lock, then the recipient's policy.
     *
     * A mute is a Tribunal sentence and comes first for the same reason it does
     * in every room; a locked account is not posting anywhere either.
     */
    private fun requireCanPost(fromUserId: Long, toUserId: Long, topic: String? = null) {
        if (accountLockProvider.lockFor(fromUserId) != null) {
            throw ApiException(HttpStatus.LOCKED, "Your account is locked")
        }

        val refusal = directMessageGuard.refusalFor(fromUserId, toUserId) ?: return

        if (topic == null) {
            directMessageGuard.requireCanMessage(fromUserId, toUserId)

            return
        }

        // Over STOMP the refusal rides the private error topic the composer
        // already listens on, rather than an HTTP status nothing would see.
        throw ChatException(StompErrorCode.CHAT_DM_NOT_ALLOWED, refusal.message, topic, fromUserId)
    }

    /** The quoted message, if it is in this thread; the guard refuses it when it is hidden. */
    private fun resolveReplyTo(replyToId: String?, roomKey: String): ChatMessage? {
        if (replyToId == null) return null

        return chatRepository
            .findById(java.util.UUID.fromString(replyToId))
            .orElse(null)
            ?.takeIf { it.lobbyGameId == roomKey }
    }

    private fun load(conversationId: Long, userId: Long): DirectConversation {
        val conversation =
            conversationRepository
                .findById(conversationId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No conversation with id $conversationId") }

        if (!conversation.isParticipant(userId)) {
            throw ApiException(HttpStatus.FORBIDDEN, "That conversation is not yours")
        }

        return conversation
    }

    private fun inboxPage(): Pageable = PageRequest.of(0, INBOX_SIZE)

    companion object {
        const val PREVIEW_LENGTH = 140

        /**
         * How many threads the inbox and the badge look at.
         *
         * A ceiling rather than paging, because the inbox is ordered by recency
         * and nobody scrolls to their thousandth-most-recent conversation — but
         * an account that has been spammed really can have one, and an
         * unbounded read is both a large response and an unread count per row
         * behind it. The badge undercounting past this is the honest trade.
         */
        const val INBOX_SIZE = 100

        /** The destination half of `/topic/user/{userId}/conversation/{id}`. */
        fun destinationFor(conversationId: Long): String = "/conversation/$conversationId"

        fun topicFor(userId: Long, conversationId: Long): String =
            "/topic/user/$userId${destinationFor(conversationId)}"
    }
}
