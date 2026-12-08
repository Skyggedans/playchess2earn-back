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
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import java.time.Duration

/**
 * Creates the recordings bucket, the private files bucket and the public files
 * bucket on the self-hosted MinIO, and keeps each one exactly as open as it
 * should be (EG-885, EG-888).
 *
 * This used to be the one-shot `minio-init` service, on MinIO's `mc` image,
 * which MinIO no longer publishes. A bucket is created only when it is
 * missing, so existing objects are never touched; MinIO creates it private.
 *
 * - The recordings and the private files stay private: a policy an older init
 *   left on either is deleted, which is what `mc anonymous set none` did
 *   (EG-639).
 * - The public files (avatars, brand logos) get one policy, written on every
 *   pass so a broader one set by hand is narrowed again: anonymous
 *   `s3:GetObject` on `<bucket>/` objects. No `s3:ListBucket`, so nobody can
 *   enumerate the pictures, and no write of any kind.
 *
 * No lifecycle rule is ever written: recordings retention is the app's own
 * sweep, which keeps a recording a Tribunal case still holds.
 *
 * Two replicas race on a fresh store; the loser's "already yours" counts as
 * created. A store that is down never fails the boot and is never given up
 * on: the attempts run off the startup thread, every 15 s for ten minutes and
 * then once a minute until they succeed (EG-888: MinIO crash-looped for about
 * ten minutes during EG-885's rollout, and an initializer that had stopped by
 * then needed a manual restart). Until then only the file features answer 503.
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
                ensureUntilReady { Thread.sleep(it) }
            }
    }

    /** Repeats [ensureBuckets] until one pass succeeds, sleeping through [sleep] in between. */
    fun ensureUntilReady(sleep: (Duration) -> Unit) {
        var attempt = 0

        while (!ensureBuckets()) {
            if (attempt == FAST_ATTEMPTS - 1) {
                log.error(
                    "The S3 buckets are still not ready after {} attempts; file uploads answer 503, retrying every {} s",
                    FAST_ATTEMPTS,
                    SLOW_DELAY.seconds,
                )
            }
            sleep(delayAfter(attempt))
            attempt++
        }
    }

    /** One pass over every bucket; true when each exists with the policy it should have. */
    fun ensureBuckets(): Boolean {
        val closed = listOf(props.bucket, props.privateBucket).filter { it.isNotBlank() }.distinct()
        val open = props.publicBucket.takeIf { it.isNotBlank() }

        if (open != null && open in closed) {
            log.error("S3_PUBLIC_BUCKET names {}, a private bucket; it is left private and never opened", open)
        }

        val results =
            closed.map { bucket -> attempt(bucket) { ensureClosed(bucket) } } +
                listOfNotNull(open?.takeUnless { it in closed }).map { bucket -> attempt(bucket) { ensureOpenForReading(bucket) } }

        return results.all { it }
    }

    private fun attempt(
        bucket: String,
        step: () -> Unit,
    ): Boolean =
        try {
            step()
            true
        } catch (e: Exception) {
            log.warn("S3 bucket {} is not ready: {}", bucket, e.message)
            false
        }

    private fun ensureClosed(bucket: String) {
        create(bucket)

        try {
            val _ = s3.deleteBucketPolicy(DeleteBucketPolicyRequest.builder().bucket(bucket).build())
        } catch (e: S3Exception) {
            if (e.statusCode() != NOT_FOUND && e.awsErrorDetails()?.errorCode() != "NoSuchBucketPolicy") throw e
        }
    }

    private fun ensureOpenForReading(bucket: String) {
        create(bucket)

        val _ = s3.putBucketPolicy(PutBucketPolicyRequest.builder().bucket(bucket).policy(readObjectsPolicy(bucket)).build())
    }

    private fun create(bucket: String) {
        if (exists(bucket)) return

        try {
            val _ = s3.createBucket(CreateBucketRequest.builder().bucket(bucket).build())

            log.info("Created S3 bucket {}", bucket)
        } catch (e: S3Exception) {
            // The other replica was first: either code, depending on the store.
            if (e !is BucketAlreadyOwnedByYouException && e !is BucketAlreadyExistsException) throw e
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

    private fun delayAfter(attempt: Int): Duration = if (attempt < FAST_ATTEMPTS) FAST_DELAY else SLOW_DELAY

    private companion object {
        /** Forty attempts 15 s apart: the first ten minutes. */
        const val FAST_ATTEMPTS = 40
        const val NOT_FOUND = 404
        val FAST_DELAY: Duration = Duration.ofSeconds(15)
        val SLOW_DELAY: Duration = Duration.ofSeconds(60)

        /** Anonymous reads of the bucket's objects, and nothing else: not the listing, not a write. */
        fun readObjectsPolicy(bucket: String): String =
            """{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},""" +
                """"Action":["s3:GetObject"],"Resource":["arn:aws:s3:::$bucket/*"]}]}"""
    }
}

private val log = LoggerFactory.getLogger(S3BucketInitializer::class.java)
