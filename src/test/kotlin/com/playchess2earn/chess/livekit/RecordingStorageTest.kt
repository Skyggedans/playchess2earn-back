package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.storage.S3Properties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response
import software.amazon.awssdk.services.s3.model.S3Error
import software.amazon.awssdk.services.s3.model.S3Object

/**
 * Deleting a round's recording from the bucket (EG-639).
 *
 * By prefix, not by the one key the egress reported: a round restarted after a
 * failure writes a second file under the same prefix, and a round whose egress
 * never reported back has no key at all. A bucket that refuses one object
 * fails the call, so the retention sweep never records as gone a video that is
 * still there.
 */
class RecordingStorageTest {
    private val s3 = mock(S3Client::class.java)

    private val storage = RecordingStorage(s3, S3Properties(bucket = "pc2e-recordings"))

    private fun listing(
        vararg keys: String,
        next: String? = null,
    ): ListObjectsV2Response =
        ListObjectsV2Response
            .builder()
            .contents(keys.map { S3Object.builder().key(it).build() })
            .isTruncated(next != null)
            .nextContinuationToken(next)
            .build()

    private fun deletedKeys(times: Int = 1): List<List<String>> {
        val captor = ArgumentCaptor.forClass(DeleteObjectsRequest::class.java)

        verify(s3, times(times)).deleteObjects(captor.capture())

        return captor.allValues.map { request ->
            assertThat(request.bucket()).isEqualTo("pc2e-recordings")

            request.delete().objects().map { it.key() }
        }
    }

    @Test
    fun `every object under the prefix is deleted`() {
        given(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .willReturn(listing("recordings/g1/round-1/a.mp4", "recordings/g1/round-1/b.mp4"))
        given(s3.deleteObjects(any(DeleteObjectsRequest::class.java))).willReturn(DeleteObjectsResponse.builder().build())

        val deleted = storage.deletePrefix("recordings/g1/round-1/")

        val listed = ArgumentCaptor.forClass(ListObjectsV2Request::class.java)

        verify(s3).listObjectsV2(listed.capture())
        assertThat(listed.value.bucket()).isEqualTo("pc2e-recordings")
        assertThat(listed.value.prefix()).isEqualTo("recordings/g1/round-1/")
        assertThat(deletedKeys()).containsExactly(listOf("recordings/g1/round-1/a.mp4", "recordings/g1/round-1/b.mp4"))
        assertThat(deleted).isEqualTo(2)
    }

    @Test
    fun `an empty prefix deletes nothing`() {
        given(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).willReturn(listing())

        val deleted = storage.deletePrefix("recordings/g1/round-1/")

        verify(s3, never()).deleteObjects(any(DeleteObjectsRequest::class.java))
        assertThat(deleted).isEqualTo(0)
    }

    @Test
    fun `a listing longer than one page is deleted page by page`() {
        given(s3.listObjectsV2(any(ListObjectsV2Request::class.java)))
            .willReturn(listing("recordings/g1/round-1/a.mp4", next = "t1"), listing("recordings/g1/round-1/b.mp4"))
        given(s3.deleteObjects(any(DeleteObjectsRequest::class.java))).willReturn(DeleteObjectsResponse.builder().build())

        val deleted = storage.deletePrefix("recordings/g1/round-1/")

        val listed = ArgumentCaptor.forClass(ListObjectsV2Request::class.java)

        verify(s3, times(2)).listObjectsV2(listed.capture())
        assertThat(listed.allValues.map { it.continuationToken() }).containsExactly(null, "t1")
        assertThat(deletedKeys(times = 2)).containsExactly(listOf("recordings/g1/round-1/a.mp4"), listOf("recordings/g1/round-1/b.mp4"))
        assertThat(deleted).isEqualTo(2)
    }

    @Test
    fun `an object the bucket refuses to delete fails the call`() {
        // DeleteObjects answers 200 and names the keys it kept in the body.
        given(s3.listObjectsV2(any(ListObjectsV2Request::class.java))).willReturn(listing("recordings/g1/round-1/a.mp4"))
        given(s3.deleteObjects(any(DeleteObjectsRequest::class.java))).willReturn(
            DeleteObjectsResponse
                .builder()
                .errors(S3Error.builder().key("recordings/g1/round-1/a.mp4").code("AccessDenied").build())
                .build(),
        )

        assertThatThrownBy { storage.deletePrefix("recordings/g1/round-1/") }.hasMessageContaining("AccessDenied")
    }

    @Test
    fun `a blank prefix is refused rather than read as the whole bucket`() {
        assertThatThrownBy { storage.deletePrefix(" ") }.isInstanceOf(IllegalArgumentException::class.java)

        verify(s3, never()).listObjectsV2(any(ListObjectsV2Request::class.java))
    }
}
