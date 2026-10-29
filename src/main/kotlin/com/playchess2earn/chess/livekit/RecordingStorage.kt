package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.storage.S3Properties
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.Delete
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.ObjectIdentifier

/**
 * The recordings bucket, for the one thing the egress does not do itself:
 * taking a round's video away once nobody may keep it (EG-639).
 */
@Component
class RecordingStorage(
    private val s3: S3Client,
    private val props: S3Properties,
) {
    /**
     * Deletes every object under [prefix]; returns how many.
     *
     * A page of the listing at a time, which is also the most one
     * DeleteObjects call takes. That call answers 200 and names in its body
     * the keys it could not delete, so any such key throws here: the caller
     * must not record as gone a video that is still in the bucket.
     */
    fun deletePrefix(prefix: String): Int {
        // A blank prefix lists the whole bucket.
        require(prefix.isNotBlank()) { "A recording prefix is never blank" }

        var deleted = 0
        var token: String? = null

        do {
            val page =
                s3.listObjectsV2(
                    ListObjectsV2Request
                        .builder()
                        .bucket(props.bucket)
                        .prefix(prefix)
                        .continuationToken(token)
                        .build(),
                )
            val objects = page.contents().map { ObjectIdentifier.builder().key(it.key()).build() }

            if (objects.isNotEmpty()) {
                val response =
                    s3.deleteObjects(
                        DeleteObjectsRequest
                            .builder()
                            .bucket(props.bucket)
                            .delete(
                                Delete
                                    .builder()
                                    .objects(objects)
                                    .quiet(true)
                                    .build(),
                            ).build(),
                    )
                val refused = response.errors()

                check(refused.isEmpty()) {
                    val first = refused[0]

                    "${refused.size} of ${objects.size} objects under $prefix were not deleted, the first ${first.key()}: ${first.code()}"
                }

                deleted += objects.size
            }

            token = page.nextContinuationToken()
        } while (page.isTruncated == true)

        return deleted
    }
}
