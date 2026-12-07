package com.playchess2earn.chess.shared.storage

import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.S3Exception
import java.time.Duration

/**
 * Creates the recordings bucket and the private files bucket on the
 * self-hosted MinIO, and keeps both closed to anonymous readers (EG-885).
 *
 * This used to be the one-shot `minio-init` service, on MinIO's `mc` image,
 * which MinIO no longer publishes. A bucket is created only when it is
 * missing, so existing recordings are never touched; MinIO creates it private,
 * and a policy an older init left on it is deleted, which is what
 * `mc anonymous set none` did (EG-639). No policy and no lifecycle rule is
 * ever written: recordings retention is the app's own sweep, which keeps a
 * recording a Tribunal case still holds.
 *
 * Two replicas race on a fresh store; the loser's "already yours" counts as
 * created. A store that is down never fails the boot: the attempts run off
 * the startup thread and are repeated for a while, and until they succeed
 * only the file features answer 503.
 *
 * On AWS — no [S3Properties.endpoint] — buckets are provisioned outside the
 * app and nothing here runs.
 */
@Component
class S3BucketInitializer(
    private val s3: S3Client,
    private val props: S3Properties,
) {
    val enabled: Boolean = !props.endpoint.isNullOrBlank()

    @EventListener(ApplicationReadyEvent::class)
    fun onReady() {
        if (!enabled) return

        val _ =
            Thread.ofVirtual().name("s3-bucket-init").start {
                repeat(ATTEMPTS) { attempt ->
                    if (ensureBuckets()) return@start

                    if (attempt < ATTEMPTS - 1) Thread.sleep(RETRY_DELAY)
                }
                log.error("The S3 buckets are still not ready after {} attempts; file uploads will answer 503", ATTEMPTS)
            }
    }

    /** One pass over both buckets; true when each exists with no policy on it. */
    fun ensureBuckets(): Boolean =
        listOf(props.bucket, props.privateBucket)
            .filter { it.isNotBlank() }
            .distinct()
            .map { bucket ->
                try {
                    ensure(bucket)
                    true
                } catch (e: Exception) {
                    log.warn("S3 bucket {} is not ready: {}", bucket, e.message)
                    false
                }
            }.all { it }

    private fun ensure(bucket: String) {
        if (!exists(bucket)) {
            try {
                val _ = s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build())

                log.info("Created S3 bucket {}", bucket)
            } catch (e: S3Exception) {
                // The other replica was first: either code, depending on the store.
                if (e !is BucketAlreadyOwnedByYouException && e !is BucketAlreadyExistsException) throw e
            }
        }

        try {
            val _ = s3.deleteBucketPolicy(DeleteBucketPolicyRequest.builder().bucket(bucket).build())
        } catch (e: S3Exception) {
            if (e.statusCode() != NOT_FOUND && e.awsErrorDetails()?.errorCode() != "NoSuchBucketPolicy") throw e
        }
    }

    private fun exists(bucket: String): Boolean =
        try {
            val _ = s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
            true
        } catch (e: S3Exception) {
            if (e !is NoSuchBucketException && e.statusCode() != NOT_FOUND) throw e

            false
        }

    private companion object {
        const val ATTEMPTS = 40
        const val NOT_FOUND = 404
        val RETRY_DELAY: Duration = Duration.ofSeconds(15)
    }
}

private val log = LoggerFactory.getLogger(S3BucketInitializer::class.java)
