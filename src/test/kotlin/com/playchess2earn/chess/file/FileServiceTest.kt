package com.playchess2earn.chess.file

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.storage.S3Properties
import com.playchess2earn.chess.shared.util.FileUtil
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.FileSystemResource
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockMultipartFile
import org.springframework.web.multipart.MultipartFile
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectResponse

/**
 * Avatars and brand logos are written to the self-hosted MinIO's public files
 * bucket (EG-888), not to Google Cloud Storage.
 *
 * The bucket is the one place anonymous reads are allowed, and only of
 * objects, so the URL handed back is a plain, stable, path-style address on
 * the public origin the files host serves: `<public endpoint>/<bucket>/<key>`.
 * The key stays a bare random UUID, which is what `FileUtil` finds again when
 * a replaced picture is tidied away.
 */
class FileServiceTest {
    private val s3 = mock(S3Client::class.java)

    private val props =
        S3Properties(
            endpoint = "http://minio:9000",
            publicEndpoint = "https://files.playinchess.com",
            bucket = "pc2e-recordings",
            publicBucket = "playinchess-public-files",
            pathStyleAccess = true,
        )

    private val service = FileService(s3, props)

    private fun png() = MockMultipartFile("file", "me.png", "image/png", byteArrayOf(1, 2, 3))

    private fun uploaded(): PutObjectRequest {
        val captor = ArgumentCaptor.forClass(PutObjectRequest::class.java)

        verify(s3).putObject(captor.capture(), any(RequestBody::class.java))

        return captor.value
    }

    @Test
    fun `an upload lands in the public files bucket under a random uuid with its content type and no acl`() {
        given(s3.putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java)))
            .willReturn(PutObjectResponse.builder().build())

        val key = service.uploadFile(png())
        val request = uploaded()

        assertThat(key).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        assertThat(request.bucket()).isEqualTo("playinchess-public-files")
        assertThat(request.key()).isEqualTo(key)
        assertThat(request.contentType()).isEqualTo("image/png")
        assertThat(request.acl()).isNull()
        assertThat(request.grantRead()).isNull()
    }

    @Test
    fun `two uploads never share a key`() {
        given(s3.putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java)))
            .willReturn(PutObjectResponse.builder().build())

        assertThat(service.uploadFile(png())).isNotEqualTo(service.uploadFile(png()))
    }

    @Test
    fun `the url is the public origin, the bucket and the key, path-style`() {
        assertThat(service.getFileUrl("4f1c2b8e-0d7a-4c55-9b21-6a3e8f0c1d2e"))
            .isEqualTo("https://files.playinchess.com/playinchess-public-files/4f1c2b8e-0d7a-4c55-9b21-6a3e8f0c1d2e")
    }

    @Test
    fun `a trailing slash on the public origin does not double up`() {
        val slashed = FileService(s3, props.copy(publicEndpoint = "https://files.playinchess.com/"))

        assertThat(slashed.getFileUrl("k")).isEqualTo("https://files.playinchess.com/playinchess-public-files/k")
    }

    @Test
    fun `with no public origin the url falls back to the endpoint`() {
        val dev = FileService(s3, props.copy(publicEndpoint = null, endpoint = "http://localhost:9000"))

        assertThat(dev.getFileUrl("k")).isEqualTo("http://localhost:9000/playinchess-public-files/k")
    }

    @Test
    fun `the url carries the key the tidy-up finds again`() {
        val key = "4f1c2b8e-0d7a-4c55-9b21-6a3e8f0c1d2e"

        assertThat(FileUtil.fileNameFromUrl(service.getFileUrl(key))).isEqualTo(key)
    }

    @Test
    fun `a file without a name is refused before anything is written`() {
        // MockMultipartFile turns a null name into "", so a bare mock it is.
        val nameless = mock(MultipartFile::class.java)

        assertThatThrownBy { service.uploadFile(nameless) }
            .isInstanceOf(ApiException::class.java)
            .extracting("statusCode")
            .isEqualTo(HttpStatus.BAD_REQUEST)
        verify(s3, never()).putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java))
    }

    @Test
    fun `an unreachable store answers 503, not 500`() {
        given(s3.putObject(any(PutObjectRequest::class.java), any(RequestBody::class.java)))
            .willThrow(SdkClientException.create("Connection refused"))

        assertThatThrownBy { service.uploadFile(png()) }
            .isInstanceOf(ApiException::class.java)
            .extracting("statusCode")
            .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
    }

    @Test
    fun `a delete removes the key from the public files bucket`() {
        given(s3.deleteObject(any(DeleteObjectRequest::class.java))).willReturn(DeleteObjectResponse.builder().build())
        val captor = ArgumentCaptor.forClass(DeleteObjectRequest::class.java)

        service.deleteFile("4f1c2b8e-0d7a-4c55-9b21-6a3e8f0c1d2e")

        verify(s3).deleteObject(captor.capture())
        assertThat(captor.value.bucket()).isEqualTo("playinchess-public-files")
        assertThat(captor.value.key()).isEqualTo("4f1c2b8e-0d7a-4c55-9b21-6a3e8f0c1d2e")
    }

    @Test
    fun `the public bucket defaults to its own name and S3_PUBLIC_BUCKET overrides it`() {
        assertThat(bind(emptyMap()).publicBucket).isEqualTo("playinchess-public-files")
        assertThat(bind(mapOf("S3_PUBLIC_BUCKET" to "stand-public")).publicBucket).isEqualTo("stand-public")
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
