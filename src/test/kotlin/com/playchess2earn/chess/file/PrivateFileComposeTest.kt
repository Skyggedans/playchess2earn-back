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
    fun `production runs MinIO without a profile`() {
        assertThat(prod.getValue("minio")).doesNotContainKey("profiles")
    }

    @Test
    fun `production MinIO refuses to start without a root pair of its own`() {
        val environment = prod.getValue("minio")["environment"] as Map<*, *>

        assertThat(environment["MINIO_ROOT_USER"].toString()).startsWith("\${MINIO_ROOT_USER:?")
        assertThat(environment["MINIO_ROOT_PASSWORD"].toString()).startsWith("\${MINIO_ROOT_PASSWORD:?")
        assertThat(File("docker-compose.prod.yml").readLines().filterNot { it.trimStart().startsWith("#") })
            .noneMatch { "minioadmin" in it && "MINIO_ROOT" in it }
    }

    @Test
    fun `every MinIO runs an image that can still be pulled, pinned by digest`() {
        // MinIO stopped publishing images: quay.io/minio/* and minio/* on
        // Docker Hub refuse every pull, and the prod host had none cached.
        val files =
            listOf("docker-compose.yml", "docker-compose.prod.yml", "docker-compose.override.yml", "docker-compose.e2e-cluster.yml")
        val images = files.mapNotNull { services(it)["minio"]?.get("image")?.toString() }

        assertThat(images).isNotEmpty().allMatch { it == MINIO_IMAGE }
        assertThat(files.flatMap { File(it).readLines() }.filterNot { it.trimStart().startsWith("#") })
            .noneMatch { "quay.io/minio/" in it || "image: minio/" in it }
    }

    @Test
    fun `nothing waits on MinIO, so a sick MinIO cannot hold the stack back`() {
        listOf("docker-compose.yml", "docker-compose.prod.yml").forEach { file ->
            services(file).forEach { (name, service) ->
                val dependsOn = service["depends_on"] as? Map<*, *> ?: return@forEach
                val minio = dependsOn["minio"] as? Map<*, *>

                assertThat(dependsOn.keys).describedAs("$file $name").doesNotContain("minio-init")
                if (name == "pc2e") assertThat(dependsOn.keys).describedAs("$file pc2e").doesNotContain("minio")
                if (minio != null) assertThat(minio["condition"]).describedAs("$file $name").isEqualTo("service_started")
            }
        }
    }

    @Test
    fun `the deploy hands a root-owned data directory to the image's own user once`() {
        val deploy = File("scripts/deploy.sh").readText()

        assertThat(deploy).contains("65532:65532")
        assertThat(deploy).contains("minio_data")
    }

    @Test
    fun `every compose up in the deploy, the rollback's included, comes after the data directory is handed over`() {
        // EG-888: during EG-885's rollout MinIO crash-looped for ten minutes on
        // a root-owned minio_data. A rollback recreated it without any chown.
        val lines = deployCode()
        val ups = lines.indices.filter { "run docker compose up" in lines[it] }
        val handovers = lines.indices.filter { lines[it].trim() == "prepare_minio_data" }

        assertThat(ups).hasSizeGreaterThanOrEqualTo(2)
        ups.forEachIndexed { n, up ->
            val previousUp = if (n == 0) -1 else ups[n - 1]

            assertThat(handovers)
                .describedAs("a handover between line ${previousUp + 1} and the compose up on line ${up + 1}")
                .anyMatch { it in (previousUp + 1) until up }
        }

        val definition = lines.indexOfFirst { it.trim().startsWith("prepare_minio_data()") }
        val body = lines.drop(definition).takeWhile { it.trim() != "}" }.joinToString("\n")

        assertThat(definition).isGreaterThanOrEqualTo(0).isLessThan(handovers.min())
        assertThat(body).contains("65532", "minio_data", "chown")
    }

    @Test
    fun `a deploy whose pull changed the deploy script finishes as the new script, with the old sha kept`() {
        // Bash keeps reading the file it started on; git replaces it under a
        // new inode, so the pulled steps (the minio_data handover among them)
        // would only run on the next deploy.
        val lines = deployCode()
        val pull = lines.indexOfFirst { "run git pull --ff-only" in it }
        val reExec = lines.indexOfFirst { "exec \"\$CHECKOUT/scripts/deploy.sh\"" in it && "ORIGINAL_ARGS" in it }
        val deployUp = lines.indexOfLast { "run docker compose up -d" in it }

        assertThat(reExec).isGreaterThan(pull).isLessThan(deployUp)
        assertThat(lines.subList(pull, reExec).joinToString("\n")).contains("scripts/deploy.sh")
        assertThat(lines.joinToString("\n")).contains("PC2E_DEPLOY_OLD_SHA")
    }

    @Test
    fun `the deploy script parses`() {
        val process = ProcessBuilder("bash", "-n", "scripts/deploy.sh").redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()

        assertThat(process.waitFor()).describedAs(output).isZero()
    }

    @Test
    fun `the test site may write neither of the real site's file buckets`() {
        val deploy = deployCode().joinToString("\n")

        assertThat(deploy).contains("for bucket in S3_PUBLIC_BUCKET S3_PRIVATE_BUCKET; do")
        assertThat(deploy).contains("playinchess-public-files|playinchess-private-files")
        assertThat(deploy).doesNotContain("GCP_BUCKET_NAME")
    }

    private fun deployCode(): List<String> = File("scripts/deploy.sh").readLines().filterNot { it.trimStart().startsWith("#") }

    @Test
    fun `the production-shaped e2e cluster keeps MinIO off`() {
        val cluster = services("docker-compose.e2e-cluster.yml")

        assertThat(cluster.getValue("minio")["profiles"] as List<*>).containsExactly("e2e-cluster-off")
    }

    private companion object {
        const val MINIO_IMAGE = "cgr.dev/chainguard/minio@sha256:b76ffa2ab2e8ce1e2616995370c6c512c8acca40643f3c4240be6b1a67ae504c"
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
