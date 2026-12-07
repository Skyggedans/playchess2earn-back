package com.playchess2earn.chess.file

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.storage.S3Properties
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * Object storage for files that must never be publicly readable: identity
 * documents and appeal attachments.
 *
 * They live in the self-hosted S3 store the recordings use (EG-885), on the
 * same endpoint and keys, in a bucket of their own ([S3Properties.privateBucket])
 * that `minio-init` creates with no anonymous policy. Nothing here ever sets an
 * ACL or a grant on an object, so the bucket's private default is all there is.
 *
 * A reader reaches a file through [signedUrl] or [signedDownloadUrl] and nothing
 * else: a presigned GET, signed on [S3Properties.publicEndpoint] by the same
 * [S3Presigner] that signs recording links, so the host in the link is the one
 * the browser can reach.
 *
 * For development and E2E runs there may be no store: when
 * `private-files.local-dir` is set, files live under that directory instead,
 * the bucket is never touched, and there are no signed links.
 */
@Service
class PrivateFileService(
    private val s3: S3Client,
    private val presigner: S3Presigner,
    private val props: S3Properties,
    @param:Value("\${private-files.local-dir:}") private val localDir: String,
) {
    private val localRoot: Path? =
        localDir.takeIf { it.isNotBlank() }?.let {
            Path.of(it).toAbsolutePath().normalize().also { root ->
                log.warn("Private documents are stored on the local disk at {}; never in production", root)
            }
        }

    fun upload(
        key: String,
        bytes: ByteArray,
        contentType: String,
    ): String {
        localRoot?.let { root ->
            val target = resolveLocal(root, key)

            Files.createDirectories(target.parent)
            Files.write(target, bytes)

            return key
        }

        val request =
            PutObjectRequest
                .builder()
                .bucket(requireBucket())
                .key(key)
                .contentType(contentType)
                // No .acl(...) and no grants. Deliberately, and permanently.
                .build()
        try {
            val _ = s3.putObject(request, RequestBody.fromBytes(bytes))
        } catch (e: SdkException) {
            // MinIO down or unreachable: the rest of the app runs on, and the
            // uploader is told to try later rather than handed a 500.
            log.warn("Private file upload failed: {}", e.message)

            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Document storage is unavailable")
        }

        return key
    }

    /** A time-limited link to one object. It is a bearer credential: do not log it. */
    fun signedUrl(
        key: String,
        ttl: Duration,
    ): String = presign(key, ttl, attachment = false)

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
    ): String = presign(key, ttl, attachment = true)

    /**
     * Removes one object; false when there was nothing there.
     *
     * S3's DeleteObject answers 204 whether or not the key existed, so the
     * object is looked up first. A purge must be safe to run twice.
     */
    fun delete(key: String): Boolean {
        localRoot?.let { root ->
            return Files.deleteIfExists(resolveLocal(root, key))
        }

        val bucket = requireBucket()

        try {
            val _ = s3.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build())
        } catch (e: S3Exception) {
            if (e is NoSuchKeyException || e.statusCode() == HttpStatus.NOT_FOUND.value()) return false

            throw e
        }

        val _ = s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build())

        return true
    }

    private fun presign(
        key: String,
        ttl: Duration,
        attachment: Boolean,
    ): String {
        if (localRoot != null) {
            throw ApiException(HttpStatus.NOT_IMPLEMENTED, "Signed links are not available on local storage")
        }

        val get =
            GetObjectRequest
                .builder()
                .bucket(requireBucket())
                .key(key)
                .apply { if (attachment) responseContentDisposition("attachment") }
                .build()
        val request =
            GetObjectPresignRequest
                .builder()
                .signatureDuration(ttl)
                .getObjectRequest(get)
                .build()

        return presigner
            .presignGetObject(request)
            .url()
            .toString()
    }

    /** A key is a relative path under the root; anything that resolves outside it is refused. */
    private fun resolveLocal(
        root: Path,
        key: String,
    ): Path {
        val target = root.resolve(key).normalize()

        require(target != root && target.startsWith(root)) { "Storage key escapes the local directory" }

        return target
    }

    private fun requireBucket(): String =
        props.privateBucket.ifBlank {
            // At use, not at startup: a deployment without the bucket still
            // boots, still reports standing, and only refuses uploads.
            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Document storage is not configured")
        }
}

private val log = LoggerFactory.getLogger(PrivateFileService::class.java)
