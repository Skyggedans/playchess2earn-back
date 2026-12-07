package com.playchess2earn.chess.file

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.storage.S3Config
import com.playchess2earn.chess.shared.storage.S3Properties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.FileSystemResource
import org.springframework.http.HttpStatus
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectResponse
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * Identity documents and appeal attachments in the self-hosted S3 store
 * (EG-885), in a bucket of their own beside the recordings one.
 *
 * The presigner is the real one `S3Config` builds, so the links are signed
 * exactly as production signs them: on the browser-reachable public endpoint,
 * not the Docker-internal one the server uploads through.
 */
class PrivateFileServiceTest {
    private val s3 = mock(S3Client::class.java)

    private val props =
        S3Properties(
            endpoint = "http://minio:9000",
            publicEndpoint = "https://files.example.test",
            accessKey = "test-access",
            secretKey = "test-secret",
            bucket = "pc2e-recordings",
            privateBucket = "kyc-private",
            pathStyleAccess = true,
        )

    private val presigner = S3Config(props).s3Presigner()

    private fun <T> nn(value: T?): T = value as T

    private fun service(
        properties: S3Properties = props,
        localDir: String = "",
    ) = PrivateFileService(s3, presigner, properties, localDir)

    private fun query(url: String): Map<String, String> =
        URI(url)
            .rawQuery
            .split("&")
            .associate { decode(it.substringBefore("=")) to decode(it.substringAfter("=")) }

    private fun decode(value: String): String = URLDecoder.decode(value, Charsets.UTF_8)

    @Test
    fun `an uploaded object goes to the private bucket under its key and never carries an ACL`() {
        // An ACL slipping onto one of these publishes a passport photograph.
        val captor = ArgumentCaptor.forClass(PutObjectRequest::class.java)

        val key = service().upload("kyc/1/selfie/abc", byteArrayOf(1, 2, 3), "image/jpeg")

        verify(s3).putObject(nn(captor.capture()), nn(any(RequestBody::class.java)))
        assertThat(key).isEqualTo("kyc/1/selfie/abc")
        assertThat(captor.value.bucket()).isEqualTo("kyc-private")
        assertThat(captor.value.key()).isEqualTo("kyc/1/selfie/abc")
        assertThat(captor.value.contentType()).isEqualTo("image/jpeg")
        assertThat(captor.value.aclAsString()).isNull()
        assertThat(captor.value.grantRead()).isNull()
        assertThat(captor.value.grantFullControl()).isNull()
    }

    @Test
    fun `an unconfigured bucket refuses the upload rather than guessing one`() {
        assertThatThrownBy { service(props.copy(privateBucket = "")).upload("k", byteArrayOf(1), "image/jpeg") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Document storage is not configured")
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
    }

    @Test
    fun `a store that cannot be reached refuses the upload with 503, not a 500`() {
        given(s3.putObject(nn(any(PutObjectRequest::class.java)), nn(any(RequestBody::class.java))))
            .willThrow(SdkClientException.create("Connection refused"))

        assertThatThrownBy { service().upload("kyc/1/selfie/abc", byteArrayOf(1), "image/jpeg") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Document storage is unavailable")
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
    }

    @Test
    fun `a signed link names the public endpoint, the private bucket and the key, and expires with its ttl`() {
        val url = service().signedUrl("kyc/1/selfie/abc", Duration.ofMinutes(5))

        assertThat(url).startsWith("https://files.example.test/kyc-private/kyc/1/selfie/abc?")
        assertThat(url).doesNotContain("minio:9000")
        assertThat(query(url)).containsEntry("X-Amz-Expires", "300")
        assertThat(query(url)).containsKey("X-Amz-Signature")
        assertThat(query(url)).doesNotContainKey("response-content-disposition")
    }

    @Test
    fun `a signed download link saves the file instead of opening it, inside the signature`() {
        val url = service().signedDownloadUrl("appeals/9/abc", Duration.ofMinutes(10))

        assertThat(url).startsWith("https://files.example.test/kyc-private/appeals/9/abc?")
        assertThat(query(url)).containsEntry("response-content-disposition", "attachment")
        assertThat(query(url)).containsEntry("X-Amz-Expires", "600")
    }

    @Test
    fun `without a public endpoint the link is signed on the internal one`() {
        val internal = props.copy(publicEndpoint = null)
        val url = PrivateFileService(s3, S3Config(internal).s3Presigner(), internal, "").signedUrl("k", Duration.ofMinutes(5))

        assertThat(url).startsWith("http://minio:9000/kyc-private/k?")
    }

    @Test
    fun `deleting an object removes it from the private bucket`() {
        given(s3.headObject(any(HeadObjectRequest::class.java))).willReturn(HeadObjectResponse.builder().build())
        given(s3.deleteObject(any(DeleteObjectRequest::class.java))).willReturn(DeleteObjectResponse.builder().build())
        val captor = ArgumentCaptor.forClass(DeleteObjectRequest::class.java)

        assertThat(service().delete("kyc/1/selfie/abc")).isTrue()

        verify(s3).deleteObject(captor.capture())
        assertThat(captor.value.bucket()).isEqualTo("kyc-private")
        assertThat(captor.value.key()).isEqualTo("kyc/1/selfie/abc")
    }

    @Test
    fun `deleting an object that is already gone answers false and does not throw`() {
        // A purge has to be safe to run twice.
        given(s3.headObject(any(HeadObjectRequest::class.java)))
            .willThrow(NoSuchKeyException.builder().statusCode(404).build())

        assertThat(service().delete("kyc/1/selfie/gone")).isFalse()

        verify(s3, never()).deleteObject(any(DeleteObjectRequest::class.java))
    }

    @Test
    fun `a bare 404 on the head request is read as gone too`() {
        given(s3.headObject(any(HeadObjectRequest::class.java))).willThrow(S3Exception.builder().statusCode(404).build())

        assertThat(service().delete("kyc/1/selfie/gone")).isFalse()
    }

    @Test
    fun `with a local dir an upload is a file under it and a delete removes it`(
        @TempDir dir: Path,
    ) {
        val local = service(localDir = dir.toString())

        assertThat(local.upload("kyc/1/selfie/abc", byteArrayOf(1, 2, 3), "image/jpeg")).isEqualTo("kyc/1/selfie/abc")
        assertThat(Files.readAllBytes(dir.resolve("kyc/1/selfie/abc"))).containsExactly(1, 2, 3)

        assertThat(local.delete("kyc/1/selfie/abc")).isTrue()
        assertThat(Files.exists(dir.resolve("kyc/1/selfie/abc"))).isFalse()
        assertThat(local.delete("kyc/1/selfie/abc")).isFalse()

        verify(s3, never()).putObject(nn(any(PutObjectRequest::class.java)), nn(any(RequestBody::class.java)))
    }

    @Test
    fun `a signed URL is not available on local storage`(
        @TempDir dir: Path,
    ) {
        assertThatThrownBy { service(localDir = dir.toString()).signedUrl("k", Duration.ofMinutes(5)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Signed links are not available on local storage")
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.NOT_IMPLEMENTED)
        assertThatThrownBy { service(localDir = dir.toString()).signedDownloadUrl("k", Duration.ofMinutes(5)) }
            .isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `a key escaping the directory is refused`(
        @TempDir dir: Path,
    ) {
        val local = service(localDir = dir.resolve("private").toString())

        assertThatThrownBy { local.upload("../outside", byteArrayOf(1), "image/jpeg") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { local.upload("/etc/passwd", byteArrayOf(1), "image/jpeg") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { local.delete("../outside") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(Files.exists(dir.resolve("outside"))).isFalse()
    }

    @Test
    fun `the private bucket defaults to its own name and the recordings bucket keeps pc2e-recordings`() {
        val bound = bind(emptyMap())

        assertThat(bound.privateBucket).isEqualTo("playinchess-private-files")
        assertThat(bound.bucket).isEqualTo("pc2e-recordings")
    }

    @Test
    fun `S3_PRIVATE_BUCKET names the private bucket, which shares the recordings endpoint and keys`() {
        val bound =
            bind(
                mapOf(
                    "S3_PRIVATE_BUCKET" to "stand-private",
                    "S3_ENDPOINT" to "http://minio:9000",
                    "S3_PUBLIC_ENDPOINT" to "https://files.playinchess.com",
                ),
            )

        assertThat(bound.privateBucket).isEqualTo("stand-private")
        assertThat(bound.endpoint).isEqualTo("http://minio:9000")
        assertThat(bound.publicEndpoint).isEqualTo("https://files.playinchess.com")
    }

    @Test
    fun `no Google Cloud setting is left for private files`() {
        val yaml = Files.readString(Path.of("src/main/resources/application.yml"))

        assertThat(yaml).doesNotContain("GCP_KYC_BUCKET_NAME", "private-bucket:\n    name:")
        assertThat(yaml).contains("private-bucket: \${S3_PRIVATE_BUCKET:playinchess-private-files}")
    }

    private fun bind(variables: Map<String, String>): S3Properties {
        val yaml = YamlPropertySourceLoader().load("application.yml", FileSystemResource("src/main/resources/application.yml"))
        val environment =
            StandardEnvironment().apply {
                propertySources.addFirst(
                    SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables),
                )
                yaml.forEach { propertySources.addLast(it) }
            }

        return Binder.get(environment).bindOrCreate("s3", S3Properties::class.java)
    }
}
