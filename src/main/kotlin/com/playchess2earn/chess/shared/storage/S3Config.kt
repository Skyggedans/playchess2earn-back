package com.playchess2earn.chess.shared.storage

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.net.URI


@Configuration
class S3Config(
    private val props: S3Properties,
) {
    private val serviceConfig: S3Configuration = S3Configuration.builder()
        .pathStyleAccessEnabled(props.pathStyleAccess)
        .build()

    @Bean
    fun s3Client(): S3Client {
        val builder = S3Client.builder()
            .region(Region.of(props.region))
            .serviceConfiguration(serviceConfig)

        if (!props.endpoint.isNullOrBlank()) {
            builder.endpointOverride(URI.create(props.endpoint))
        }

        staticCredentials()?.let { builder.credentialsProvider(it) }

        return builder.build()
    }

    @Bean
    fun s3Presigner(): S3Presigner {
        val builder = S3Presigner.builder()
            .region(Region.of(props.region))
            .serviceConfiguration(serviceConfig)

        // Use publicEndpoint for presigned URLs so the host in the signed URL is
        // reachable from the browser. Fall back to endpoint (then SDK default).
        val presignEndpoint = props.publicEndpoint?.takeIf { it.isNotBlank() }
            ?: props.endpoint?.takeIf { it.isNotBlank() }

        if (presignEndpoint != null) {
            builder.endpointOverride(URI.create(presignEndpoint))
        }

        staticCredentials()?.let { builder.credentialsProvider(it) }

        return builder.build()
    }

    /** Static credentials if both access/secret are set; otherwise null = default provider chain. */
    private fun staticCredentials(): StaticCredentialsProvider? =
        if (!props.accessKey.isNullOrBlank() && !props.secretKey.isNullOrBlank()) {
            StaticCredentialsProvider.create(
                AwsBasicCredentials.create(props.accessKey, props.secretKey)
            )
        } else null
}
