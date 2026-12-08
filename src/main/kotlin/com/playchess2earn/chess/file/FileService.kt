package com.playchess2earn.chess.file

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.storage.S3Properties
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.util.UUID

/**
 * Object storage for pictures everyone may see: avatars and brand logos.
 *
 * They live in the self-hosted MinIO (EG-888), on the endpoint and keys the
 * recordings and private files use, in a bucket of their own
 * ([S3Properties.publicBucket]) whose policy `S3BucketInitializer` keeps at
 * anonymous reads of objects and nothing more. No ACL is set on an object.
 *
 * A file's URL is stable and unsigned: `<public endpoint>/<bucket>/<key>`,
 * path-style, which is how the files host's nginx hands it to MinIO. The key
 * is a random UUID, the shape `FileUtil.fileNameFromUrl` finds again when a
 * replaced picture is tidied away.
 *
 * Every guard on what may be uploaded (type, size, magic bytes, dimensions)
 * lives with the caller — `UserService` for avatars, `SponsorLogoService` for
 * logos — and runs before a byte reaches this class.
 *
 * Pictures uploaded before EG-888 keep their Google Cloud Storage URLs in the
 * database and still render from there; a delete aimed at one is a no-op
 * here, since S3 answers a missing key with success.
 */
@Service
class FileService(
    private val s3: S3Client,
    private val props: S3Properties,
) {
    fun uploadFile(file: MultipartFile): String {
        if (file.originalFilename == null) {
            throw ApiException(HttpStatus.BAD_REQUEST, "No file name")
        }

        val key = UUID.randomUUID().toString()
        val request =
            PutObjectRequest
                .builder()
                .bucket(props.publicBucket)
                .key(key)
                .contentType(file.contentType)
                .build()

        try {
            val _ = s3.putObject(request, RequestBody.fromBytes(file.bytes))
        } catch (e: SdkException) {
            log.warn("Public file upload failed: {}", e.message)

            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "File storage is unavailable")
        }

        return key
    }

    fun deleteFile(fileName: String) {
        val _ = s3.deleteObject(DeleteObjectRequest.builder().bucket(props.publicBucket).key(fileName).build())
    }

    fun getFileUrl(fileName: String): String = "${origin()}/${props.publicBucket}/$fileName"

    /** The browser-reachable origin; on AWS, with neither endpoint set, the regional path-style one. */
    private fun origin(): String =
        (
            props.publicEndpoint?.takeIf { it.isNotBlank() }
                ?: props.endpoint?.takeIf { it.isNotBlank() }
                ?: "https://s3.${props.region}.amazonaws.com"
        ).trimEnd('/')
}

private val log = LoggerFactory.getLogger(FileService::class.java)
