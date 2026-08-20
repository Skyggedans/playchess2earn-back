package com.playchess2earn.chess.geo

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.dao.DataIntegrityViolationException


class GeoWaitlistServiceTest {

    private val repository = mock(GeoWaitlistRepository::class.java)
    private val service = GeoWaitlistService(repository)

    init {
        // A real repository echoes the saved entity back; a bare mock returns
        // null, which Kotlin's platform-type null check turns into an NPE.
        given(repository.save(nn(any(GeoWaitlistEntry::class.java)))).willAnswer { it.arguments[0] }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun saved(): GeoWaitlistEntry {
        val captor = ArgumentCaptor.forClass(GeoWaitlistEntry::class.java)

        verify(repository).save(nn(captor.capture()))

        return captor.value
    }

    @Test
    fun `normalises the address so one mailbox is one row`() {
        service.join("  Alex@X.com ", "us")

        assertThat(saved().email).isEqualTo("alex@x.com")
        assertThat(saved().countryCode).isEqualTo("US")
    }

    /**
     * A repeat submit is somebody double-clicking, not an error. The unique index
     * makes the second one a no-op, and this must not turn that into a 500 on a
     * marketing form shown to someone we have just refused service.
     */
    @Test
    fun `a duplicate is swallowed rather than surfaced`() {
        given(repository.save(nn(any(GeoWaitlistEntry::class.java))))
            .willThrow(DataIntegrityViolationException("duplicate key"))

        service.join("alex@x.com", "US")
    }

    @Test
    fun `an unresolved region still records the address`() {
        service.join("alex@x.com", null)

        assertThat(saved().countryCode).isNull()
    }

    @Test
    fun `an empty address is not stored`() {
        service.join("   ", "US")

        verify(repository, never()).save(nn(any(GeoWaitlistEntry::class.java)))
    }
}
