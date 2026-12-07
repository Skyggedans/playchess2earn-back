package com.playchess2earn.chess.file

import com.playchess2earn.chess.shared.storage.S3BucketInitializer
import com.playchess2earn.chess.shared.storage.S3Config
import com.playchess2earn.chess.shared.storage.S3Properties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * The private files store against a real MinIO, the one production runs
 * (EG-885): what the mocks cannot prove is that MinIO accepts the links the
 * presigner signs, and refuses everything else on a private bucket.
 *
 * The container is a singleton for the class and never stopped by hand;
 * Testcontainers' reaper removes it when the JVM exits.
 */
class PrivateFileServiceMinioTest {
    private val props =
        S3Properties(
            endpoint = endpoint,
            publicEndpoint = endpoint,
            accessKey = ROOT_USER,
            secretKey = ROOT_PASSWORD,
            bucket = "pc2e-recordings",
            privateBucket = PRIVATE_BUCKET,
            pathStyleAccess = true,
        )

    private val config = S3Config(props)

    private val s3 = config.s3Client()

    private val service = PrivateFileService(s3, config.s3Presigner(), props, "")

    private val http = HttpClient.newHttpClient()

    init {
        // The backend's own start-up step, as production runs it (no mc).
        assertThat(S3BucketInitializer(s3, props).ensureBuckets()).isTrue()
    }

    private fun get(url: String): HttpResponse<ByteArray> =
        http.send(HttpRequest.newBuilder(URI(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

    @Test
    fun `an uploaded file reads back through its signed link and through nothing else`() {
        service.upload("kyc/1/selfie/abc", byteArrayOf(1, 2, 3), "image/jpeg")

        val signed = get(service.signedUrl("kyc/1/selfie/abc", Duration.ofMinutes(5)))
        val anonymous = get("$endpoint/$PRIVATE_BUCKET/kyc/1/selfie/abc")

        assertThat(signed.statusCode()).isEqualTo(200)
        assertThat(signed.body()).containsExactly(1, 2, 3)
        assertThat(signed.headers().firstValue("Content-Type")).hasValue("image/jpeg")
        assertThat(anonymous.statusCode()).isEqualTo(403)
    }

    @Test
    fun `a download link makes the browser save the file`() {
        service.upload("appeals/9/abc", "%PDF-1.4".toByteArray(), "application/pdf")

        val response = get(service.signedDownloadUrl("appeals/9/abc", Duration.ofMinutes(5)))

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.headers().firstValue("Content-Disposition")).hasValue("attachment")
    }

    @Test
    fun `a download link edited back to inline is refused`() {
        service.upload("appeals/9/def", "%PDF-1.4".toByteArray(), "application/pdf")

        val edited =
            service
                .signedDownloadUrl("appeals/9/def", Duration.ofMinutes(5))
                .replace("response-content-disposition=attachment", "response-content-disposition=inline")

        assertThat(get(edited).statusCode()).isEqualTo(403)
    }

    @Test
    fun `a link past its ttl is refused`() {
        service.upload("kyc/1/id_document/old", byteArrayOf(9), "image/png")
        val url = service.signedUrl("kyc/1/id_document/old", Duration.ofSeconds(1))

        Thread.sleep(2_500)

        assertThat(get(url).statusCode()).isEqualTo(403)
    }

    @Test
    fun `a purge removes the object and is safe to run twice`() {
        service.upload("kyc/2/selfie/gone", byteArrayOf(1), "image/jpeg")

        assertThat(service.delete("kyc/2/selfie/gone")).isTrue()
        assertThat(service.delete("kyc/2/selfie/gone")).isFalse()
        assertThat(get(service.signedUrl("kyc/2/selfie/gone", Duration.ofMinutes(5))).statusCode()).isEqualTo(404)
    }

    @Test
    fun `the start-up step creates both buckets private`() {
        val names = s3.listBuckets().buckets().map { it.name() }

        assertThat(names).contains("pc2e-recordings", PRIVATE_BUCKET)
        assertThat(get("$endpoint/pc2e-recordings/").statusCode()).isEqualTo(403)
        assertThat(get("$endpoint/$PRIVATE_BUCKET/").statusCode()).isEqualTo(403)
    }

    @Test
    fun `a recordings bucket an older init opened to anonymous reads is closed again at start-up`() {
        s3.putObject(PutObjectRequest.builder().bucket("pc2e-recordings").key("r/1.mp4").build(), RequestBody.fromBytes(byteArrayOf(7)))
        s3.putBucketPolicy(PutBucketPolicyRequest.builder().bucket("pc2e-recordings").policy(publicRead("pc2e-recordings")).build())
        assertThat(get("$endpoint/pc2e-recordings/r/1.mp4").statusCode()).isEqualTo(200)

        assertThat(S3BucketInitializer(s3, props).ensureBuckets()).isTrue()

        assertThat(get("$endpoint/pc2e-recordings/r/1.mp4").statusCode()).isEqualTo(403)
    }

    private fun publicRead(bucket: String): String =
        """
        {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
        "Action":["s3:GetObject"],"Resource":["arn:aws:s3:::$bucket/*"]}]}
        """.trimIndent()

    private companion object {
        const val ROOT_USER = "eg885-test"
        const val ROOT_PASSWORD = "eg885-test-password"
        const val PRIVATE_BUCKET = "playinchess-private-files"

        /** The image every compose file runs (EG-885): MinIO publishes none any more. */
        val minio: GenericContainer<*> =
            GenericContainer(
                "cgr.dev/chainguard/minio@sha256:b76ffa2ab2e8ce1e2616995370c6c512c8acca40643f3c4240be6b1a67ae504c",
            ).withCommand("server", "/tmp/minio")
                .withEnv("MINIO_ROOT_USER", ROOT_USER)
                .withEnv("MINIO_ROOT_PASSWORD", ROOT_PASSWORD)
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000))
                .apply { start() }

        val endpoint: String = "http://${minio.host}:${minio.getMappedPort(9000)}"
    }
}
