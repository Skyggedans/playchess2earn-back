package com.playchess2earn.chess.shared.storage

import org.springframework.boot.context.properties.ConfigurationProperties


/**
 * S3 / S3-compatible storage config.
 *
 * - Production: AWS S3. Leave [endpoint] blank, set [region] and [bucket].
 *   Credentials come from the default AWS provider chain (IAM role preferred).
 * - Dev: MinIO. Set [endpoint] to `http://minio:9000`, [pathStyleAccess] = true,
 *   and supply [accessKey] / [secretKey] explicitly.
 *
 * Currently dedicated to recording uploads (game replays). The existing
 * user-avatar storage continues to use GCP Cloud Storage.
 */
@ConfigurationProperties(prefix = "s3")
data class S3Properties(
    /** Custom S3 endpoint URL (set for MinIO; leave blank/null for AWS). */
    val endpoint: String? = null,

    /**
     * Browser-reachable endpoint used when generating presigned URLs. For
     * MinIO in Docker: backend↔MinIO traffic goes through [endpoint] = `http://minio:9000`
     * (internal Docker DNS) while the URL returned to the browser must be
     * `http://localhost:9000`. If null, [endpoint] is used.
     */
    val publicEndpoint: String? = null,

    /** AWS region. Required by SDK; for MinIO any value works. */
    val region: String = "us-east-1",

    /** Static access key. Leave blank in prod to use the default credential chain. */
    val accessKey: String? = null,

    /** Static secret key. Leave blank in prod to use the default credential chain. */
    val secretKey: String? = null,

    /** Bucket name where Egress uploads recordings. */
    val bucket: String,

    /** Force path-style addressing (`<endpoint>/<bucket>/<key>`). Required for MinIO. */
    val pathStyleAccess: Boolean = false,
)
