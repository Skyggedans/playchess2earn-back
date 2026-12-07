package com.playchess2earn.chess.file

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * Identity documents and appeal attachments live in the self-hosted MinIO
 * beside the recordings (EG-885), not in Google Cloud Storage.
 *
 * So MinIO is no longer an optional extra of the recordings feature in
 * production: an identity check uploads to it. The prod overlay runs it with
 * no profile, and its root pair has no default there — a host without one in
 * `.env` fails `docker compose config` instead of booting MinIO as
 * minioadmin.
 */
class PrivateFileComposeTest {
    private val base = services("docker-compose.yml")
    private val prod = services("docker-compose.prod.yml")

    @Test
    fun `the backend is told the private bucket and no Google bucket for documents`() {
        val environment = (base.getValue("pc2e")["environment"] as List<*>).map { it.toString() }

        assertThat(environment).contains("S3_PRIVATE_BUCKET=\${S3_PRIVATE_BUCKET:-playinchess-private-files}")
        assertThat(environment).noneMatch { it.startsWith("GCP_KYC_BUCKET_NAME") }
    }

    @Test
    fun `no compose file or env example names the Google private bucket any more`() {
        val files =
            File(".")
                .listFiles { file -> file.name.startsWith("docker-compose") && file.name.endsWith(".yml") }
                .orEmpty()
                .toList() + File(".env.example") + File("deploy/gcp-stand/env.test.example")

        assertThat(files.filter { "GCP_KYC_BUCKET_NAME" in it.readText() }).isEmpty()
    }

    @Test
    fun `production runs MinIO and its bucket init without a profile`() {
        assertThat(prod.getValue("minio")).doesNotContainKey("profiles")
        assertThat(prod.getValue("minio-init")).doesNotContainKey("profiles")
    }

    @Test
    fun `production MinIO refuses to start without a root pair of its own`() {
        listOf("minio", "minio-init").forEach { service ->
            val environment = prod.getValue(service)["environment"] as Map<*, *>

            assertThat(environment["MINIO_ROOT_USER"].toString()).startsWith("\${MINIO_ROOT_USER:?")
            assertThat(environment["MINIO_ROOT_PASSWORD"].toString()).startsWith("\${MINIO_ROOT_PASSWORD:?")
        }
        assertThat(File("docker-compose.prod.yml").readLines().filterNot { it.trimStart().startsWith("#") })
            .noneMatch { "minioadmin" in it && "MINIO_ROOT" in it }
    }

    @Test
    fun `the bucket init reads its root pair from its environment, never from a default in its command`() {
        val entrypoint = base.getValue("minio-init")["entrypoint"].toString()

        assertThat(entrypoint).contains("\$\$MINIO_ROOT_USER", "\$\$MINIO_ROOT_PASSWORD")
        assertThat(entrypoint).doesNotContain("minioadmin")
    }

    @Test
    fun `the production-shaped e2e cluster keeps MinIO off`() {
        val cluster = services("docker-compose.e2e-cluster.yml")

        assertThat(cluster.getValue("minio")["profiles"] as List<*>).containsExactly("e2e-cluster-off")
        assertThat(cluster.getValue("minio-init")["profiles"] as List<*>).containsExactly("e2e-cluster-off")
    }

    /** Compose's own merge tags (`!reset`, `!override`) mean nothing to SnakeYAML; the keys are what is read. */
    private fun services(path: String): Map<String, Map<String, Any?>> {
        val compose: Map<String, Any?> =
            Yaml().load(
                File(path)
                    .readText()
                    .replace(Regex("!(reset|override)\\b"), ""),
            )

        @Suppress("UNCHECKED_CAST")
        return compose.getValue("services") as Map<String, Map<String, Any?>>
    }
}
