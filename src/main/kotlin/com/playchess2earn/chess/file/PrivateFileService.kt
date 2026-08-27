package com.playchess2earn.chess.file

import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Object storage for files that must never be publicly readable.
 *
 * The whole difference from [FileService] is one thing this class does NOT do:
 * it never calls `setAcl`. [FileService] writes every object with an
 * `allUsers:READER` ACL, which is right for an avatar and a brand logo and would
 * be a published passport here. That service is left exactly as it is — its
 * public reads are a shipped contract for two other features, and quietly
 * tightening it from over here would be an unreviewed change to both.
 *
 * The bucket is a SEPARATE one, provisioned with uniform bucket-level access on
 * and public access prevention enforced, so the ACL mistake is impossible rather
 * than merely avoided.
 *
 * A reader reaches a file through [signedUrl] and nothing else. Note that V4
 * signing needs credentials that can sign — a service-account private key, which
 * every current deployment mounts. On Workload Identity there is no key and
 * `signUrl` fails at call time rather than at startup; that migration needs
 * `SignUrlOption.signWith(...)` or the IAM `signBlob` permission.
 */
@Service
class PrivateFileService(
    @param:Value("\${gcp.private-bucket.name:}") private val bucketName: String,
    private val storage: Storage,
) {
    fun upload(key: String, bytes: ByteArray, contentType: String): String {
        val blobInfo =
            BlobInfo
                .newBuilder(BlobId.of(requireBucket(), key))
                .setContentType(contentType)
                // No .setAcl(...). Deliberately, and permanently.
                .build()

        storage.create(blobInfo, bytes)

        return key
    }

    /** A time-limited link to one object. It is a bearer credential: do not log it. */
    fun signedUrl(key: String, ttl: Duration): String =
        storage
            .signUrl(
                BlobInfo.newBuilder(BlobId.of(requireBucket(), key)).build(),
                ttl.seconds,
                TimeUnit.SECONDS,
                Storage.SignUrlOption.withV4Signature(),
            ).toString()

    /**
     * Removes one object; false when there was nothing there.
     *
     * Not [FileService.deleteFile]'s shape, which resolves the blob and calls
     * `delete()` on it and so throws when the object is already gone. A purge
     * must be safe to run twice.
     */
    fun delete(key: String): Boolean = storage.delete(BlobId.of(requireBucket(), key))

    private fun requireBucket(): String =
        bucketName.ifBlank {
            // At use, not at startup: a deployment without the bucket still
            // boots, still reports standing, and only refuses uploads.
            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Document storage is not configured")
        }
}
