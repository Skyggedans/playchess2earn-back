package com.playchess2earn.chess.shared.storage

import org.springframework.boot.context.properties.ConfigurationProperties


/**
 * S3 / S3-compatible storage config.
 *
 * - Self-hosted MinIO (production and dev): [endpoint] = `http://minio:9000`,
 *   [publicEndpoint] = the browser-reachable origin, [pathStyleAccess] = true,
 *   and [accessKey] / [secretKey] explicitly.
 * - AWS S3: leave [endpoint] blank and set [region]; credentials come from the
 *   default AWS provider chain (IAM role preferred).
 *
 * Two buckets on one endpoint and one key pair: [bucket] for the recordings
 * Egress uploads, and [privateBucket] for identity documents and appeal
 * attachments (EG-885). Both are private; a reader only ever gets a
 * short-lived presigned link, signed on [publicEndpoint]. Avatars and brand
 * logos still use GCP Cloud Storage (`FileService`).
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

    /**
     * Bucket for identity documents and appeal attachments (`PrivateFileService`),
     * never readable anonymously. Blank refuses uploads with 503.
     */
    val privateBucket: String = "playinchess-private-files",

    /** Force path-style addressing (`<endpoint>/<bucket>/<key>`). Required for MinIO. */
    val pathStyleAccess: Boolean = false,
)
