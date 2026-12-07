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
import software.amazon.awssdk.services.s3.model.S3Exception

/**
 * The backend creates its own buckets (EG-885): MinIO no longer publishes the
 * `mc` image the one-shot `minio-init` ran on, so nothing else would.
 *
 * Both buckets, created only when missing, and a policy left by an older init
 * that opened one to anonymous reads is removed, which is what
 * `mc anonymous set none` did. No policy and no lifecycle rule is ever
 * written: recordings retention is the app's own sweep (EG-639). Two replicas
 * race on a fresh store, so the loser's "already yours" is a success, and a
 * store that is down never fails the boot.
 */
class S3BucketInitializerTest {
    private val s3 = mock(S3Client::class.java)

    private val props =
        S3Properties(
            endpoint = "http://minio:9000",
            bucket = "pc2e-recordings",
            privateBucket = "playinchess-private-files",
            pathStyleAccess = true,
        )

    private val initializer = S3BucketInitializer(s3, props)

    private fun noPolicy() =
        given(s3.deleteBucketPolicy(any(DeleteBucketPolicyRequest::class.java)))
            .willReturn(DeleteBucketPolicyResponse.builder().build())

    private fun createdBuckets(times: Int): List<String> {
        val captor = ArgumentCaptor.forClass(CreateBucketRequest::class.java)

        verify(s3, times(times)).createBucket(captor.capture())

        return captor.allValues.map { it.bucket() }
    }

    @Test
    fun `missing buckets are both created`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(NoSuchBucketException.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java))).willReturn(CreateBucketResponse.builder().build())
        noPolicy()

        assertThat(initializer.ensureBuckets()).isTrue()
        assertThat(createdBuckets(2)).containsExactly("pc2e-recordings", "playinchess-private-files")
    }

    @Test
    fun `a bare 404 on the head request also means missing`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(S3Exception.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java))).willReturn(CreateBucketResponse.builder().build())
        noPolicy()

        assertThat(initializer.ensureBuckets()).isTrue()
        assertThat(createdBuckets(2)).hasSize(2)
    }

    @Test
    fun `existing buckets are left as they are, with their objects`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        noPolicy()

        assertThat(initializer.ensureBuckets()).isTrue()
        verify(s3, never()).createBucket(any(CreateBucketRequest::class.java))
    }

    @Test
    fun `an anonymous policy on either bucket is taken off`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        noPolicy()
        val captor = ArgumentCaptor.forClass(DeleteBucketPolicyRequest::class.java)

        initializer.ensureBuckets()

        verify(s3, times(2)).deleteBucketPolicy(captor.capture())
        assertThat(captor.allValues.map { it.bucket() }).containsExactly("pc2e-recordings", "playinchess-private-files")
    }

    @Test
    fun `a bucket with no policy to remove is fine`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willReturn(HeadBucketResponse.builder().build())
        given(s3.deleteBucketPolicy(any(DeleteBucketPolicyRequest::class.java)))
            .willThrow(S3Exception.builder().statusCode(404).build())

        assertThat(initializer.ensureBuckets()).isTrue()
    }

    @Test
    fun `the other replica creating the bucket first is a success`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(NoSuchBucketException.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java)))
            .willThrow(BucketAlreadyOwnedByYouException.builder().statusCode(409).build())
        noPolicy()

        assertThat(initializer.ensureBuckets()).isTrue()
    }

    @Test
    fun `a store that cannot be reached answers false and throws nothing`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(SdkClientException.create("Connection refused"))

        assertThat(initializer.ensureBuckets()).isFalse()
    }

    @Test
    fun `no bucket policy and no lifecycle rule is ever written`() {
        given(s3.headBucket(any(HeadBucketRequest::class.java))).willThrow(NoSuchBucketException.builder().statusCode(404).build())
        given(s3.createBucket(any(CreateBucketRequest::class.java))).willReturn(CreateBucketResponse.builder().build())
        noPolicy()

        initializer.ensureBuckets()

        verify(s3, never()).putBucketPolicy(any(PutBucketPolicyRequest::class.java))
        verify(s3, never()).putBucketLifecycleConfiguration(any(PutBucketLifecycleConfigurationRequest::class.java))
    }

    @Test
    fun `on AWS, with no endpoint, the buckets are provisioned outside the app and nothing is called`() {
        val aws = S3BucketInitializer(s3, props.copy(endpoint = null))

        assertThat(aws.enabled).isFalse()
        assertThat(initializer.enabled).isTrue()
        verifyNoInteractions(s3)
    }
}
