package com.playchess2earn.chess.livekit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The recordings bucket is not anonymously readable (EG-639).
 *
 * A recording carries the players' cameras, and soon their screens. The
 * server hands it out only as a short-lived presigned URL
 * (`RecordingService.presignGet`), which needs no bucket policy at all.
 * `minio-init` used to set the bucket to anonymous download, and the prod
 * overlay overrides only that service's profile and image, so MinIO in
 * production served every object to anyone who could name its key.
 */
class RecordingBucketPolicyTest {
    @Test
    fun `minio-init takes anonymous access off the recordings bucket and the private files bucket`() {
        val policyLines =
            File("docker-compose.yml")
                .readLines()
                .map { it.trim().removeSuffix("&&").trim() }
                .filter { it.startsWith("mc anonymous") }

        assertThat(policyLines).containsExactly(
            "mc anonymous set none local/\$\$S3_BUCKET",
            "mc anonymous set none local/\$\$S3_PRIVATE_BUCKET",
        )
    }

    @Test
    fun `minio-init creates both buckets, named as the app and Egress name them`() {
        val text = File("docker-compose.yml").readText()

        assertThat(text).contains("mc mb --ignore-existing local/\$\$S3_BUCKET")
        assertThat(text).contains("mc mb --ignore-existing local/\$\$S3_PRIVATE_BUCKET")
        assertThat(text).contains("S3_BUCKET: \${S3_BUCKET:-pc2e-recordings}")
        assertThat(text).contains("S3_PRIVATE_BUCKET: \${S3_PRIVATE_BUCKET:-playinchess-private-files}")
    }

    @Test
    fun `no compose file puts a lifecycle rule on a bucket`() {
        // Recordings retention is the app's sweep (RecordingRetentionService):
        // a recording a Tribunal case still holds outlives its 30 days, which
        // a bucket-wide expiry rule would delete regardless (EG-639, EG-885).
        val lifecycle =
            composeFiles()
                .flatMap { it.readLines() }
                .filter { "mc ilm" in it || "mc lifecycle" in it }

        assertThat(lifecycle).isEmpty()
    }

    @Test
    fun `no compose file opens a bucket to anonymous readers`() {
        val policies =
            composeFiles()
                .flatMap { it.readLines() }
                .flatMap { line -> ANONYMOUS_POLICY.findAll(line).map { it.groupValues[1] } }

        assertThat(policies).containsOnly("none")
    }

    private fun composeFiles(): List<File> =
        File(".")
            .listFiles { file -> file.name.startsWith("docker-compose") && file.name.endsWith(".yml") }
            .orEmpty()
            .toList()

    private companion object {
        /**
         * `mc anonymous set <policy>`, `set-json <file>`, and the older
         * `mc policy set`.
         */
        val ANONYMOUS_POLICY = Regex("""mc (?:anonymous|policy) set\S*\s+(\S+)""")
    }
}
