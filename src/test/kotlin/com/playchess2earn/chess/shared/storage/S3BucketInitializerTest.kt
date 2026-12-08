package com.playchess2earn.chess.shared.storage

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.services.s3.model.CreateBucketResponse
import software.amazon.awssdk.services.s3.model.DeleteBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.DeleteBucketPolicyResponse
import software.amazon.awssdk.services.s3.model.HeadBucketRequest
import software.amazon.awssdk.services.s3.model.HeadBucketResponse
import software.amazon.awssdk.services.s3.model.NoSuchBucketException
import software.amazon.awssdk.services.s3.model.PutBucketLifecycleConfigurationRequest
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest
import software.amazon.awssdk.services.s3.model.PutBucketPolicyResponse
import software.amazon.awssdk.services.s3.model.S3Exception
import java.time.Duration

/**
 * The backend creates its own buckets (EG-885): MinIO no longer publishes the
 * `mc` image the one-shot `minio-init` ran on, so nothing else would.
 *
 * All three buckets, created only when missing. The recordings and the
 * private files stay closed: a policy left by an older init that opened one
 * to anonymous reads is removed, which is what `mc anonymous set none` did.
 * The public files bucket (EG-888: avatars and brand logos) gets exactly one
 * policy, anonymous GetObject on its objects and nothing else — no listing,
 * no writes. No lifecycle rule is ever written: recordings retention is the
 * app's own sweep (EG-639). Two replicas race on a fresh store, so the
 * loser's "already yours" is a success, and a store that is down never fails
 * the boot and is never given up on.
 */
class S3BucketInitializerTest {
    private val s3 = mock(S3Client::class.java)

    private val props =
        S3Properties(
            endpoint = "http://minio:9000",
            bucket = "pc2e-recordings",
            privateBucket = "playinchess-private-files",
            publicBucket = "playinchess-public-files",
            pathStyleAccess = true,
        )

    private val initializer = S3BucketInitializer(s3, props)

    private fun policiesAccepted() {
        given(s3.deleteBucketPolicy(any(DeleteBucketPolicyRequest::class.java)))
            .willReturn(DeleteBucketPolicyResponse.builder().build())
        given(s3.putBucketPolicy(any(PutBucketPolicyRequest::class.java)))
            .willReturn(PutBucketPolicyResponse.builder().build())
    }

    private fun createdBuckets(times: Int): List<String> {
        val captor = ArgumentCaptor.forClass(CreateBucketRequest::class.java)

        verify(s3, times(times)).createBucket(captor.capture())

        return captor.allValues.map { it.bucket() }
    }

    private fun writtenPolicies(times: Int): List<PutBucketPolicyRequest> {
        val captor = ArgumentCaptor.forClass(PutBucketPolicyRequest::class.java)

        verify(s3, times(times)).putBucketPolicy(captor.capture())

        return captor.allValues
    }

    @Test
    fun `missing buckets are all created`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(NoSuchBucketException.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java))).willReturn(CreateBucketResponse.builder().build())
        policiesAccepted()

        assertThat(initializer.ensureBuckets()).isTrue()
        assertThat(createdBuckets(3)).containsExactly("pc2e-recordings", "playinchess-private-files", "playinchess-public-files")
    }

    @Test
    fun `a bare 404 on the head request also means missing`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(S3Exception.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java))).willReturn(CreateBucketResponse.builder().build())
        policiesAccepted()

        assertThat(initializer.ensureBuckets()).isTrue()
        assertThat(createdBuckets(3)).hasSize(3)
    }

    @Test
    fun `existing buckets are left as they are, with their objects`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        policiesAccepted()

        assertThat(initializer.ensureBuckets()).isTrue()
        verify(s3, never()).createBucket(any(CreateBucketRequest::class.java))
    }

    @Test
    fun `an anonymous policy on the recordings or the private files is taken off`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        policiesAccepted()
        val captor = ArgumentCaptor.forClass(DeleteBucketPolicyRequest::class.java)

        initializer.ensureBuckets()

        verify(s3, times(2)).deleteBucketPolicy(captor.capture())
        assertThat(captor.allValues.map { it.bucket() }).containsExactly("pc2e-recordings", "playinchess-private-files")
    }

    @Test
    fun `the public files bucket gets anonymous reads of its objects and nothing else`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        policiesAccepted()

        initializer.ensureBuckets()

        val policy = writtenPolicies(1).single()

        assertThat(policy.bucket()).isEqualTo("playinchess-public-files")
        assertThat(policy.policy()).isEqualTo(
            """{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"AWS":["*"]},""" +
                """"Action":["s3:GetObject"],"Resource":["arn:aws:s3:::playinchess-public-files/*"]}]}""",
        )
        assertThat(policy.policy()).doesNotContain("ListBucket", "PutObject", "DeleteObject", "s3:*")
    }

    @Test
    fun `a public bucket named like a private one is never opened`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        policiesAccepted()
        val misnamed = S3BucketInitializer(s3, props.copy(publicBucket = "playinchess-private-files"))

        misnamed.ensureBuckets()

        verify(s3, never()).putBucketPolicy(any(PutBucketPolicyRequest::class.java))
    }

    @Test
    fun `a bucket with no policy to remove is fine`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        given(s3.deleteBucketPolicy(any(DeleteBucketPolicyRequest::class.java)))
            .willThrow(S3Exception.builder().statusCode(404).build())
        given(s3.putBucketPolicy(any(PutBucketPolicyRequest::class.java)))
            .willReturn(PutBucketPolicyResponse.builder().build())

        assertThat(initializer.ensureBuckets()).isTrue()
    }

    @Test
    fun `the other replica creating the bucket first is a success`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(NoSuchBucketException.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java)))
            .willThrow(BucketAlreadyOwnedByYouException.builder().statusCode(409).build())
        policiesAccepted()

        assertThat(initializer.ensureBuckets()).isTrue()
    }

    @Test
    fun `a store that cannot be reached answers false and throws nothing`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(SdkClientException.create("Connection refused"))

        assertThat(initializer.ensureBuckets()).isFalse()
    }

    @Test
    fun `a public policy the store refuses leaves the pass unfinished`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        given(s3.deleteBucketPolicy(any(DeleteBucketPolicyRequest::class.java)))
            .willReturn(DeleteBucketPolicyResponse.builder().build())
        given(s3.putBucketPolicy(any(PutBucketPolicyRequest::class.java))).willThrow(SdkClientException.create("Connection reset"))

        assertThat(initializer.ensureBuckets()).isFalse()
    }

    @Test
    fun `the recordings and private files never get a policy, and no bucket gets a lifecycle rule`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(NoSuchBucketException.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java))).willReturn(CreateBucketResponse.builder().build())
        policiesAccepted()

        initializer.ensureBuckets()

        assertThat(writtenPolicies(1).map { it.bucket() }).containsExactly("playinchess-public-files")
        verify(s3, never()).putBucketLifecycleConfiguration(any(PutBucketLifecycleConfigurationRequest::class.java))
    }

    @Test
    fun `a store that stays down past the first ten minutes is still retried, once a minute, until it answers`() {
        // EG-885's rollout: MinIO crash-looped for about ten minutes on a data
        // directory it could not write, and the initializer had given up by the
        // time it came up, so nothing was created until a manual restart.
        val sleeps = mutableListOf<Duration>()

        given(s3.headBucket(any(HeadBucketRequest::class.java))).willAnswer {
            if (sleeps.size < 50) throw SdkClientException.create("Connection refused")

            HeadBucketResponse.builder().build()
        }
        policiesAccepted()

        initializer.ensureUntilReady { sleeps += it }

        assertThat(sleeps).hasSize(50)
        assertThat(sleeps.take(40)).allMatch { it == Duration.ofSeconds(15) }
        assertThat(sleeps.drop(40)).allMatch { it == Duration.ofSeconds(60) }
        assertThat(sleeps.take(40).fold(Duration.ZERO, Duration::plus)).isEqualTo(Duration.ofMinutes(10))
        assertThat(writtenPolicies(1).map { it.bucket() }).containsExactly("playinchess-public-files")
    }

    @Test
    fun `a store that answers at once is not waited on`() {
        val sleeps = mutableListOf<Duration>()

        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        policiesAccepted()

        initializer.ensureUntilReady { sleeps += it }

        assertThat(sleeps).isEmpty()
    }

    @Test
    fun `on AWS, with no endpoint, the buckets are provisioned outside the app and nothing is called`() {
        val aws = S3BucketInitializer(s3, props.copy(endpoint = null))

        assertThat(aws.enabled).isFalse()
        assertThat(initializer.enabled).isTrue()
        verifyNoInteractions(s3)
    }
}
