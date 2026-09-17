package com.playchess2earn.chess.clienterror

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.util.Date

/**
 * The admin read side: filters reach the query as typed values, the page
 * envelope carries the totals, and every timestamp leaves as epoch millis.
 */
class AdminClientErrorControllerTest {
    private val repository = mock(ClientErrorRepository::class.java)
    private val controller = AdminClientErrorController(repository)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun row(
        kind: String = "NETWORK",
        occurredAt: Long = 1_700_000_000_000,
    ) = ClientError(
        id = 5L,
        kind = kind,
        message = "DioException [connection error]",
        fingerprint = "cafebabe",
        source = "GET /players",
        httpMethod = "GET",
        httpStatus = 503,
        route = "/players",
        userId = 7L,
        buildId = "abc123",
        platform = "web",
        userAgent = "Mozilla/5.0",
        ipAddress = "203.0.113.1",
        occurredAt = Date(occurredAt),
    ).also { it.createdAt = Date(occurredAt + 1500) }

    @Test
    fun `the listing maps each row and carries the page totals`() {
        given(repository.search(isNull(), isNull(), nn(any(Date::class.java)), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(listOf(row()), PageRequest.of(0, 50), 123))

        val page = controller.list(kind = null, userId = null, since = null, page = 0, size = 50)

        assertThat(page.total).isEqualTo(123)
        assertThat(page.page).isZero()
        assertThat(page.size).isEqualTo(50)

        val item = page.items.single()

        assertThat(item.id).isEqualTo(5L)
        assertThat(item.kind).isEqualTo("NETWORK")
        assertThat(item.source).isEqualTo("GET /players")
        assertThat(item.httpStatus).isEqualTo(503)
        assertThat(item.userId).isEqualTo(7L)
        assertThat(item.occurredAt).isEqualTo(1_700_000_000_000)
        assertThat(item.createdAt).isEqualTo(1_700_000_001_500)
    }

    @Test
    fun `filters reach the query typed, with the kind normalised`() {
        given(repository.search(nn(any()), nn(any()), nn(any(Date::class.java)), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(emptyList()))

        controller.list(kind = " network ", userId = 7L, since = 1_700_000_000_000, page = 2, size = 20)

        val pageable = ArgumentCaptor.forClass(Pageable::class.java)

        verify(repository).search(eq("NETWORK"), eq(7L), nn(eq(Date(1_700_000_000_000))), nn(pageable.capture()))

        assertThat(pageable.value.pageNumber).isEqualTo(2)
        assertThat(pageable.value.pageSize).isEqualTo(20)
    }

    @Test
    fun `a blank kind is no filter at all, and no since is the epoch`() {
        // The timestamp is always bound: Postgres cannot type a null one
        // inside `:since is null`, which is how the first admin listing 500'd.
        given(repository.search(isNull(), nn(any()), nn(any(Date::class.java)), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(emptyList()))

        controller.list(kind = "  ", userId = null, since = null, page = 0, size = 50)

        verify(repository).search(isNull(), isNull(), nn(eq(Date(0))), nn(any(Pageable::class.java)))
    }

    @Test
    fun `a page size is clamped rather than refused, and the envelope says so`() {
        // The envelope reports the size the query actually ran with: a
        // caller paging by `size` would otherwise skip rows after a page
        // that claimed 5000 and held 200.
        given(repository.search(isNull(), isNull(), nn(any(Date::class.java)), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(emptyList()))

        val page = controller.list(kind = null, userId = null, since = null, page = 0, size = 5000)

        val pageable = ArgumentCaptor.forClass(Pageable::class.java)

        verify(repository).search(isNull(), isNull(), nn(any(Date::class.java)), nn(pageable.capture()))

        assertThat(pageable.value.pageSize).isEqualTo(200)
        assertThat(page.size).isEqualTo(200)
    }

    @Test
    fun `a page size of zero becomes one, in the query and in the envelope`() {
        given(repository.search(isNull(), isNull(), nn(any(Date::class.java)), nn(any(Pageable::class.java))))
            .willReturn(PageImpl(emptyList()))

        val page = controller.list(kind = null, userId = null, since = null, page = 0, size = 0)

        val pageable = ArgumentCaptor.forClass(Pageable::class.java)

        verify(repository).search(isNull(), isNull(), nn(any(Date::class.java)), nn(pageable.capture()))

        assertThat(pageable.value.pageSize).isEqualTo(1)
        assertThat(page.size).isEqualTo(1)
    }

    @Test
    fun `the summary defaults to the last twenty-four hours`() {
        given(repository.summarise(nn(any(Date::class.java)), nn(any(Pageable::class.java)))).willReturn(emptyList())

        val before = System.currentTimeMillis()

        controller.summary(since = null, limit = 50)

        val since = ArgumentCaptor.forClass(Date::class.java)

        verify(repository).summarise(nn(since.capture()), nn(any(Pageable::class.java)))

        val dayMillis = 24L * 60 * 60 * 1000

        assertThat(since.value.time).isBetween(before - dayMillis - 1000, System.currentTimeMillis() - dayMillis + 1000)
    }

    @Test
    fun `the summary maps groups with epoch-millis last-seen`() {
        val group = ClientErrorGroup("cafebabe", "NETWORK", "DioException [connection error]", 17, Date(1_700_000_000_000))

        given(repository.summarise(nn(eq(Date(1_699_000_000_000))), nn(any(Pageable::class.java)))).willReturn(listOf(group))

        val dto = controller.summary(since = 1_699_000_000_000, limit = 10).single()

        assertThat(dto.fingerprint).isEqualTo("cafebabe")
        assertThat(dto.kind).isEqualTo("NETWORK")
        assertThat(dto.sampleMessage).isEqualTo("DioException [connection error]")
        assertThat(dto.count).isEqualTo(17)
        assertThat(dto.lastSeenAt).isEqualTo(1_700_000_000_000)
    }
}
