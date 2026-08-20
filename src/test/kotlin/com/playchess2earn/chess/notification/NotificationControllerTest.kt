package com.playchess2earn.chess.notification

import com.playchess2earn.chess.notification.dto.StompNotificationDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.security.core.Authentication

class NotificationControllerTest {

    private val notificationService = mock(NotificationService::class.java)
    private val controller = NotificationController(notificationService)
    private val authentication = mock(Authentication::class.java)

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `the feed defaults to the first page of thirty`() {
        given(notificationService.getRecent(nn(any()), nn(any())))
            .willReturn(PageImpl(emptyList<StompNotificationDto>()))

        controller.getFeed(authentication)

        val captor = ArgumentCaptor.forClass(Pageable::class.java)

        verify(notificationService).getRecent(nn(any()), nn(captor.capture()))

        assertThat(captor.value.pageNumber).isZero()
        assertThat(captor.value.pageSize).isEqualTo(30)
    }

    @Test
    fun `an oversized page request is clamped instead of exporting the whole table`() {
        // A bell, not an export endpoint. Without the clamp, `size=100000`
        // materialises every notification the user ever received, maps each one
        // through the user and lobby mappers, and serialises the lot.
        given(notificationService.getRecent(nn(any()), nn(any())))
            .willReturn(PageImpl(emptyList<StompNotificationDto>()))

        controller.getFeed(authentication, page = 3, size = 100_000)

        val captor = ArgumentCaptor.forClass(Pageable::class.java)

        verify(notificationService).getRecent(nn(any()), nn(captor.capture()))

        assertThat(captor.value.pageSize).isEqualTo(100)
        assertThat(captor.value.pageNumber).isEqualTo(3)
    }

    @Test
    fun `a negative page or size is coerced back into range`() {
        given(notificationService.getRecent(nn(any()), nn(any())))
            .willReturn(PageImpl(emptyList<StompNotificationDto>()))

        controller.getFeed(authentication, page = -5, size = 0)

        val captor = ArgumentCaptor.forClass(Pageable::class.java)

        verify(notificationService).getRecent(nn(any()), nn(captor.capture()))

        assertThat(captor.value.pageNumber).isZero()
        assertThat(captor.value.pageSize).isEqualTo(1)
    }

    @Test
    fun `the feed wraps the page under a page key so the client reuses its generic model`() {
        val page = PageImpl(emptyList<StompNotificationDto>(), PageRequest.of(0, 30), 0)

        given(notificationService.getRecent(nn(any()), nn(any())))
            .willReturn(page)

        assertThat(controller.getFeed(authentication).page).isSameAs(page)
    }

    @Test
    fun `unread count is delegated and returned as an object`() {
        given(notificationService.unreadCount(authentication)).willReturn(4)

        assertThat(controller.unreadCount(authentication).count).isEqualTo(4)
        verify(notificationService).unreadCount(authentication)
    }

    @Test
    fun `mark read and mark all read delegate to the service`() {
        controller.markRead(authentication, 12)
        controller.markAllRead(authentication)

        verify(notificationService).markRead(authentication, 12)
        verify(notificationService).markAllRead(authentication)
    }

    @Test
    fun `the unread-only endpoint still exists for the STOMP seed's REST twin`() {
        given(notificationService.getAllUnread(authentication)).willReturn(emptyList())

        assertThat(controller.getAll(authentication)).isEmpty()
        verify(notificationService).getAllUnread(authentication)
    }
}
