package com.playchess2earn.chess.file

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * Avatars and brand logos moved from Google Cloud Storage to the self-hosted
 * MinIO's public files bucket (EG-888), and with them the last use of Google
 * Cloud in the backend went: the storage starter, its project, bucket and
 * credentials settings, the service-account file mounted into the backend,
 * and the fake service-account key every CI and E2E boot generated only so
 * that starter would let the context start.
 *
 * gorush keeps its own `credentials.json`: FCM is gorush's, not the backend's.
 */
class PublicFileComposeTest {
    private val base = services("docker-compose.yml")

    @Test
    fun `the backend is told the public bucket and nothing about Google Cloud`() {
        val environment = (base.getValue("pc2e")["environment"] as List<*>).map { it.toString() }

        assertThat(environment).contains("S3_PUBLIC_BUCKET=\${S3_PUBLIC_BUCKET:-playinchess-public-files}")
        assertThat(environment).noneMatch { it.startsWith("GCP_") }
    }

    @Test
    fun `the backend mounts no Google service account while gorush keeps its own`() {
        val backend = (base.getValue("pc2e")["volumes"] as List<*>).map { it.toString() }
        val gorush = (base.getValue("gorush")["volumes"] as List<*>).map { it.toString() }

        assertThat(backend).noneMatch { "credentials.json" in it }
        assertThat(gorush).contains("./credentials.json:/gorush/credentials.json:ro")
    }

    @Test
    fun `no compose file or env example sets a Google Cloud variable any more`() {
        val files =
            File(".")
                .listFiles { file -> file.name.startsWith("docker-compose") && file.name.endsWith(".yml") }
                .orEmpty()
                .toList() + File(".env.example") + File("deploy/gcp-stand/env.test.example")

        assertThat(files.filter { file -> code(file).any { "GCP_" in it } }.map { it.name }).isEmpty()
    }

    @Test
    fun `application yml has the public bucket and no Google Cloud block`() {
        val yaml = File("src/main/resources/application.yml").readText()

        assertThat(yaml).contains("public-bucket: \${S3_PUBLIC_BUCKET:playinchess-public-files}")
        assertThat(yaml).doesNotContain("GCP_", "\n  cloud:\n    gcp:", "\ngcp:")
    }

    @Test
    fun `the Google Cloud storage starter is no longer a dependency`() {
        val build = code(File("build.gradle.kts"))

        assertThat(build).noneMatch { "spring-cloud-gcp" in it || "springCloudGcpVersion" in it }
    }

    @Test
    fun `no CI or E2E boot generates a fake Google service account any more`() {
        val files =
            listOf(
                ".gitlab-ci.yml",
                "scripts/e2e-stack.sh",
                "scripts/e2e-cluster.sh",
                "docker-compose.e2e-cluster.yml",
                "docs/e2e.md",
            ).map(::File)

        assertThat(files.filter { file -> file.readText().let { "gcp.json" in it || "GCP_" in it } }.map { it.path }).isEmpty()
    }

    @Test
    fun `the env example names the public bucket`() {
        assertThat(code(File(".env.example"))).contains("S3_PUBLIC_BUCKET=playinchess-public-files")
    }

    private fun code(file: File): List<String> = file.readLines().filterNot { it.trimStart().startsWith("#") }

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
