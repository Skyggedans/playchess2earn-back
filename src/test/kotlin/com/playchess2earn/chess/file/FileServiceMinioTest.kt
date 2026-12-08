package com.playchess2earn.chess.file

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.shared.storage.S3BucketInitializer
import com.playchess2earn.chess.shared.storage.S3Config
import com.playchess2earn.chess.shared.storage.S3Properties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockMultipartFile
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.GetBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Avatars and brand logos against a real MinIO, the one production runs
 * (EG-888): what the mocks cannot prove is that the policy the start-up step
 * writes lets a stranger's browser read an uploaded picture at its public URL
 * and nothing more — no listing the bucket, no writing to it — while the
 * recordings and the private files stay closed.
 *
 * The container is a singleton for the class and never stopped by hand;
 * Testcontainers' reaper removes it when the JVM exits.
 */
class FileServiceMinioTest {
    private val props =
        S3Properties(
            endpoint = endpoint,
            publicEndpoint = endpoint,
            accessKey = ROOT_USER,
            secretKey = ROOT_PASSWORD,
            bucket = RECORDINGS_BUCKET,
            privateBucket = PRIVATE_BUCKET,
            publicBucket = PUBLIC_BUCKET,
            pathStyleAccess = true,
        )

    private val s3 = S3Config(props).s3Client()

    private val service = FileService(s3, props)

    private val http = HttpClient.newHttpClient()

    init {
        // The backend's own start-up step, as production runs it (no mc).
        assertThat(S3BucketInitializer(s3, props).ensureBuckets()).isTrue()
    }

    private fun get(url: String): HttpResponse<ByteArray> =
        http.send(HttpRequest.newBuilder(URI(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

    private fun put(url: String): HttpResponse<ByteArray> =
        http.send(
            HttpRequest.newBuilder(URI(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(byteArrayOf(6, 6, 6))).build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )

    private fun delete(url: String): HttpResponse<ByteArray> =
        http.send(HttpRequest.newBuilder(URI(url)).DELETE().build(), HttpResponse.BodyHandlers.ofByteArray())

    @Test
    fun `an uploaded avatar is readable by anyone at its public url`() {
        val key = service.uploadFile(MockMultipartFile("file", "me.png", "image/png", byteArrayOf(1, 2, 3)))
        val url = service.getFileUrl(key)

        val response = get(url)

        assertThat(url).isEqualTo("$endpoint/$PUBLIC_BUCKET/$key")
        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.body()).containsExactly(1, 2, 3)
        assertThat(response.headers().firstValue("Content-Type")).hasValue("image/png")
    }

    @Test
    fun `listing the public bucket anonymously is refused`() {
        service.uploadFile(MockMultipartFile("file", "me.png", "image/png", byteArrayOf(1)))

        assertThat(get("$endpoint/$PUBLIC_BUCKET/").statusCode()).isEqualTo(403)
        assertThat(get("$endpoint/$PUBLIC_BUCKET?list-type=2").statusCode()).isEqualTo(403)
    }

    @Test
    fun `an anonymous write to the public bucket is refused, new key or existing`() {
        val key = service.uploadFile(MockMultipartFile("file", "me.png", "image/png", byteArrayOf(1, 2, 3)))

        assertThat(put("$endpoint/$PUBLIC_BUCKET/planted.html").statusCode()).isEqualTo(403)
        assertThat(put("$endpoint/$PUBLIC_BUCKET/$key").statusCode()).isEqualTo(403)
        assertThat(delete("$endpoint/$PUBLIC_BUCKET/$key").statusCode()).isEqualTo(403)
        assertThat(get(service.getFileUrl(key)).body()).containsExactly(1, 2, 3)
        assertThat(get("$endpoint/$PUBLIC_BUCKET/planted.html").statusCode()).isEqualTo(404)
    }

    @Test
    fun `a deleted avatar is gone from its public url`() {
        val key = service.uploadFile(MockMultipartFile("file", "me.png", "image/png", byteArrayOf(1)))

        service.deleteFile(key)

        assertThat(get(service.getFileUrl(key)).statusCode()).isEqualTo(404)
    }

    @Test
    fun `the recordings and the private files still refuse an anonymous read`() {
        listOf(RECORDINGS_BUCKET, PRIVATE_BUCKET).forEach { bucket ->
            s3.putObject(PutObjectRequest.builder().bucket(bucket).key("x/1").build(), RequestBody.fromBytes(byteArrayOf(7)))

            assertThat(get("$endpoint/$bucket/x/1").statusCode()).describedAs(bucket).isEqualTo(403)
            assertThat(get("$endpoint/$bucket/").statusCode()).describedAs(bucket).isEqualTo(403)
        }
    }

    @Test
    fun `the public bucket's policy is exactly anonymous GetObject on its objects`() {
        val policy = s3.getBucketPolicy(GetBucketPolicyRequest.builder().bucket(PUBLIC_BUCKET).build()).policy()
        val statements = ObjectMapper().readTree(policy)["Statement"]

        assertThat(statements).hasSize(1)
        assertThat(statements[0]["Effect"].asText()).isEqualTo("Allow")
        assertThat(statements[0]["Principal"]["AWS"].map { it.asText() }).containsExactly("*")
        assertThat(statements[0]["Action"].map { it.asText() }).containsExactly("s3:GetObject")
        assertThat(statements[0]["Resource"].map { it.asText() }).containsExactly("arn:aws:s3:::$PUBLIC_BUCKET/*")
    }

    @Test
    fun `a broader policy someone put on the public bucket is narrowed again at start-up`() {
        s3.putBucketPolicy(PutBucketPolicyRequest.builder().bucket(PUBLIC_BUCKET).policy(openToAll(PUBLIC_BUCKET)).build())
        assertThat(get("$endpoint/$PUBLIC_BUCKET/").statusCode()).isEqualTo(200)

        assertThat(S3BucketInitializer(s3, props).ensureBuckets()).isTrue()

        assertThat(get("$endpoint/$PUBLIC_BUCKET/").statusCode()).isEqualTo(403)
        assertThat(put("$endpoint/$PUBLIC_BUCKET/planted").statusCode()).isEqualTo(403)
    }

    private fun openToAll(bucket: String): String =
        """
        {"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},
        "Action":["s3:GetBucketLocation","s3:ListBucket"],"Resource":["arn:aws:s3:::$bucket"]},
        {"Effect":"Allow","Principal":{"AWS":["*"]},
        "Action":["s3:GetObject","s3:PutObject","s3:DeleteObject"],"Resource":["arn:aws:s3:::$bucket/*"]}]}
        """.trimIndent()

    private companion object {
        const val ROOT_USER = "eg888-test"
        const val ROOT_PASSWORD = "eg888-test-password"
        const val RECORDINGS_BUCKET = "pc2e-recordings"
        const val PRIVATE_BUCKET = "playinchess-private-files"
        const val PUBLIC_BUCKET = "playinchess-public-files"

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
