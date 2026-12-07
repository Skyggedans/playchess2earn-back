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
 *
 * Since EG-885 there is no `minio-init`: MinIO publishes no `mc` image any
 * more, and the backend creates both buckets itself and takes any policy off
 * them (`S3BucketInitializer`, against a real MinIO in
 * `PrivateFileServiceMinioTest`). What stays here is that no compose file
 * opens a bucket or expires one behind the app's back.
 */
class RecordingBucketPolicyTest {
    @Test
    fun `no compose file opens a bucket to anonymous readers`() {
        val policies =
            composeFiles()
                .flatMap { it.readLines() }
                .flatMap { line -> ANONYMOUS_POLICY.findAll(line).map { it.groupValues[1] } }

        assertThat(policies).allMatch { it == "none" }
    }

    @Test
    fun `no compose file runs a bucket init of its own any more`() {
        val lines = composeFiles().flatMap { it.readLines() }.filterNot { it.trimStart().startsWith("#") }

        assertThat(lines).noneMatch { it.trim().startsWith("minio-init:") }
        assertThat(lines).noneMatch { "mc mb" in it || "mc alias" in it }
    }

    @Test
    fun `no compose file puts a lifecycle rule on a bucket`() {
        // Recordings retention is the app's sweep (RecordingRetentionService):
        // a recording a Tribunal case still holds outlives its 30 days, which
        // a bucket-wide expiry rule would delete regardless (EG-639, EG-885).
        val lifecycle =
            composeFiles()
                .flatMap { it.readLines() }
                .filter { "mc ilm" in it || "mc lifecycle" in it || "put-bucket-lifecycle" in it }

        assertThat(lifecycle).isEmpty()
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
