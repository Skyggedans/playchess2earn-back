package com.playchess2earn.chess.file

import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus

class PrivateFileServiceTest {
    private val storage = mock(Storage::class.java)

    private fun <T> nn(value: T?): T = value as T

    private fun service(bucket: String = "kyc-private") = PrivateFileService(bucket, storage)

    @Test
    fun `an uploaded object never carries an ACL`() {
        // The single thing that separates this service from FileService, whose
        // objects are written world-readable. An ACL slipping onto one of these
        // publishes a passport photograph.
        val captor = ArgumentCaptor.forClass(BlobInfo::class.java)

        service().upload("kyc/1/selfie/abc", byteArrayOf(1, 2, 3), "image/jpeg")

        verify(storage).create(nn(captor.capture()), nn(any(ByteArray::class.java)))

        assertThat(captor.value.acl).isNullOrEmpty()
    }

    @Test
    fun `an uploaded object goes to the private bucket under its key`() {
        val captor = ArgumentCaptor.forClass(BlobInfo::class.java)

        service().upload("kyc/1/selfie/abc", byteArrayOf(1), "image/jpeg")

        verify(storage).create(nn(captor.capture()), nn(any(ByteArray::class.java)))

        assertThat(captor.value.blobId.bucket).isEqualTo("kyc-private")
        assertThat(captor.value.blobId.name).isEqualTo("kyc/1/selfie/abc")
        assertThat(captor.value.contentType).isEqualTo("image/jpeg")
    }

    @Test
    fun `an unconfigured bucket refuses the upload rather than guessing one`() {
        // Deliberately at use rather than at startup: a deployment without the
        // bucket still boots and still reports standing.
        assertThatThrownBy { service(bucket = "").upload("k", byteArrayOf(1), "image/jpeg") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Document storage is not configured")
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
    }

    @Test
    fun `deleting an object that is already gone does not throw`() {
        // A purge has to be safe to run twice. FileService.deleteFile resolves
        // the blob and calls delete() on it, which NPEs here; this one asks
        // storage to delete a BlobId, which simply answers false.
        given(storage.delete(nn(any(com.google.cloud.storage.BlobId::class.java)))).willReturn(false)

        assertThat(service().delete("kyc/1/selfie/gone")).isFalse()
    }
}
