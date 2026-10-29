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
    fun `minio-init takes anonymous access off the recordings bucket`() {
        val policyLines =
            File("docker-compose.yml")
                .readLines()
                .map { it.trim() }
                .filter { it.startsWith("mc anonymous") }

        assertThat(policyLines).containsExactly("mc anonymous set none local/pc2e-recordings")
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
