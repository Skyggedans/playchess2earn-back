package com.playchess2earn.chess.file

import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.playchess2earn.chess.shared.exception.ApiException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.nio.file.Files
import java.nio.file.Path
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
 *
 * For development and E2E runs there is no bucket: when `gcp.private-bucket.local-dir`
 * is set, files live under that directory instead and there are no signed links.
 * A directory and a bucket together are refused at construction, so a production
 * deployment can never half-use the disk.
 */
@Service
class PrivateFileService(
    @param:Value("\${gcp.private-bucket.name:}") private val bucketName: String,
    @param:Value("\${gcp.private-bucket.local-dir:}") private val localDir: String,
    private val storage: Storage,
) {
    private val localRoot: Path? =
        localDir.takeIf { it.isNotBlank() }?.let {
            require(bucketName.isBlank()) {
                "gcp.private-bucket.name and gcp.private-bucket.local-dir are both set; use one"
            }

            Path.of(it).toAbsolutePath().normalize().also { root ->
                log.warn("Private documents are stored on the local disk at {}; never in production", root)
            }
        }

    fun upload(key: String, bytes: ByteArray, contentType: String): String {
        localRoot?.let { root ->
            val target = resolveLocal(root, key)

            Files.createDirectories(target.parent)
            Files.write(target, bytes)

            return key
        }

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
    fun signedUrl(key: String, ttl: Duration): String {
        if (localRoot != null) {
            throw ApiException(HttpStatus.NOT_IMPLEMENTED, "Signed links are not available on local storage")
        }

        return storage
            .signUrl(
                BlobInfo.newBuilder(BlobId.of(requireBucket(), key)).build(),
                ttl.seconds,
                TimeUnit.SECONDS,
                Storage.SignUrlOption.withV4Signature(),
            ).toString()
    }

    /**
     * Like [signedUrl], but the link downloads the object instead of opening it.
     *
     * For a file a stranger chose — a PDF can carry script — the reader's
     * browser saves it rather than rendering it in a tab. The disposition is
     * part of the signature, so the link cannot be edited back to inline.
     */
    fun signedDownloadUrl(
        key: String,
        ttl: Duration,
    ): String {
        if (localRoot != null) {
            throw ApiException(HttpStatus.NOT_IMPLEMENTED, "Signed links are not available on local storage")
        }

        return storage
            .signUrl(
                BlobInfo.newBuilder(BlobId.of(requireBucket(), key)).build(),
                ttl.seconds,
                TimeUnit.SECONDS,
                Storage.SignUrlOption.withV4Signature(),
                Storage.SignUrlOption.withQueryParams(mapOf("response-content-disposition" to "attachment")),
            ).toString()
    }

    /**
     * Removes one object; false when there was nothing there.
     *
     * Not [FileService.deleteFile]'s shape, which resolves the blob and calls
     * `delete()` on it and so throws when the object is already gone. A purge
     * must be safe to run twice.
     */
    fun delete(key: String): Boolean {
        localRoot?.let { root ->
            return Files.deleteIfExists(resolveLocal(root, key))
        }

        return storage.delete(BlobId.of(requireBucket(), key))
    }

    /** A key is a relative path under the root; anything that resolves outside it is refused. */
    private fun resolveLocal(root: Path, key: String): Path {
        val target = root.resolve(key).normalize()

        require(target != root && target.startsWith(root)) { "Storage key escapes the local directory" }

        return target
    }

    private fun requireBucket(): String =
        bucketName.ifBlank {
            // At use, not at startup: a deployment without the bucket still
            // boots, still reports standing, and only refuses uploads.
            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Document storage is not configured")
        }
}

private val log = LoggerFactory.getLogger(PrivateFileService::class.java)
