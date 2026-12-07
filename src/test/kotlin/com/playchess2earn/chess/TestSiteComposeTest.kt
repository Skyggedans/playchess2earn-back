package com.playchess2earn.chess

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * `docker-compose.test-site.yml` lives in the same directory as the real
 * site's compose files and `.env` (EG-853), so nothing it says may land on the
 * real site, even through a command typed without `-p pc2e-test`.
 *
 * Compose takes the project from `-p`, then the environment, then the file's
 * own `name:`; without that name a bare `docker compose -f … up` is the real
 * project. And it recreates containers by service name: a test service named
 * like a real one would replace it, Postgres included.
 */
class TestSiteComposeTest {
    private val testSite = load("docker-compose.test-site.yml")
    private val services = testSite.getValue("services") as Map<*, *>

    @Test
    fun `the file names its own project`() {
        assertThat(testSite["name"]).isEqualTo("pc2e-test")
    }

    @Test
    fun `no test service is named like a real one`() {
        val real =
            listOf("docker-compose.yml", "docker-compose.prod.yml", "docker-compose.monitoring.yml")
                .flatMap { (load(it)["services"] as Map<*, *>).keys }
                .toSet()

        assertThat(services.keys).doesNotContainAnyElementsOf(real)
    }

    @Test
    fun `the web container still finds its backend as pc2e on the test network`() {
        val aliases =
            services.values
                .map { it as Map<*, *> }
                .flatMap { (((it["networks"] as? Map<*, *>)?.get("default") as? Map<*, *>)?.get("aliases") as? List<*>).orEmpty() }

        assertThat(aliases).contains("pc2e", "analysis-engine", "analysis-engine-lb")
    }

    @Test
    fun `nothing joins pc2e_edge, publishes past loopback or mounts the real data`() {
        val text = File("docker-compose.test-site.yml").readText()
        val ports =
            services.values
                .map { it as Map<*, *> }
                .flatMap { (it["ports"] as? List<*>).orEmpty() }
                .map { it.toString() }
        val mounts =
            services.values
                .map { it as Map<*, *> }
                .flatMap { (it["volumes"] as? List<*>).orEmpty() }
                .map { it.toString().substringBefore(":") }

        assertThat(text.lines().filterNot { it.trimStart().startsWith("#") }).noneMatch { "pc2e_edge" in it }
        assertThat(ports).isNotEmpty().allMatch { it.startsWith("127.0.0.1:") }
        assertThat(mounts).doesNotContain("./data", "./minio_data", "./secrets")
    }

    @Test
    fun `the backend cannot boot without the test site's own buckets`() {
        val backend = services.values.map { it as Map<*, *> }.single { "env_file" in it }
        val environment = (backend["environment"] as List<*>).map { it.toString() }

        assertThat(environment).anyMatch { it.startsWith("GCP_BUCKET_NAME=\${GCP_BUCKET_NAME:?") }
        assertThat(environment).anyMatch { it.startsWith("S3_PRIVATE_BUCKET=\${S3_PRIVATE_BUCKET:?") }
        assertThat(environment).noneMatch { it.startsWith("GCP_KYC_BUCKET_NAME") }
    }

    @Test
    fun `the test site's env and key files never enter a build context`() {
        val ignored = File(".dockerignore").readLines().map { it.trim() }

        assertThat(ignored).contains(".env.test*", "secrets-test/")
    }

    /** Compose's own merge tags (`!reset`, `!override`) mean nothing to SnakeYAML; the keys are what is read. */
    private fun load(path: String): Map<String, Any?> =
        Yaml().load(
            File(path)
                .readText()
                .replace(Regex("!(reset|override)\\b"), ""),
        )
}
