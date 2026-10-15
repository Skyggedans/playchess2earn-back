package com.playchess2earn.chess.file

import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class PrivateFileServiceTest {
    private val storage = mock(Storage::class.java)

    private fun <T> nn(value: T?): T = value as T

    private fun service(bucket: String = "kyc-private", localDir: String = "") =
        PrivateFileService(bucket, localDir, storage)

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

    @Test
    fun `with a local dir an upload is a file under it and a delete removes it`(@TempDir dir: Path) {
        val local = service(bucket = "", localDir = dir.toString())

        assertThat(local.upload("kyc/1/selfie/abc", byteArrayOf(1, 2, 3), "image/jpeg")).isEqualTo("kyc/1/selfie/abc")
        assertThat(Files.readAllBytes(dir.resolve("kyc/1/selfie/abc"))).containsExactly(1, 2, 3)

        assertThat(local.delete("kyc/1/selfie/abc")).isTrue()
        assertThat(Files.exists(dir.resolve("kyc/1/selfie/abc"))).isFalse()
        assertThat(local.delete("kyc/1/selfie/abc")).isFalse()
    }

    @Test
    fun `a signed URL is not available on local storage`(@TempDir dir: Path) {
        assertThatThrownBy { service(bucket = "", localDir = dir.toString()).signedUrl("k", Duration.ofMinutes(5)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Signed links are not available on local storage")
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.NOT_IMPLEMENTED)
    }

    @Test
    fun `a key escaping the directory is refused`(@TempDir dir: Path) {
        val local = service(bucket = "", localDir = dir.resolve("private").toString())

        assertThatThrownBy { local.upload("../outside", byteArrayOf(1), "image/jpeg") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { local.upload("/etc/passwd", byteArrayOf(1), "image/jpeg") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { local.delete("../outside") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(Files.exists(dir.resolve("outside"))).isFalse()
    }

    @Test
    fun `a bucket name and a local dir together refuse to start`(@TempDir dir: Path) {
        assertThatThrownBy { service(bucket = "kyc-private", localDir = dir.toString()) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("gcp.private-bucket.name")
            .hasMessageContaining("gcp.private-bucket.local-dir")
    }
}
