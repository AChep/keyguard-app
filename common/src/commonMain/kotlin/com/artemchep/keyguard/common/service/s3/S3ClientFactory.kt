package com.artemchep.keyguard.common.service.s3

import com.artemchep.keyguard.common.service.http.StorageHttpClient
import com.artemchep.keyguard.util.s3.KtorS3Client
import com.artemchep.keyguard.util.s3.S3Client
import com.artemchep.keyguard.util.s3.S3ClientConfig

fun interface S3ClientFactory {
    suspend fun create(
        config: S3ClientConfig,
    ): S3Client
}

class KtorS3ClientFactory(
    private val httpClient: StorageHttpClient,
) : S3ClientFactory {
    override suspend fun create(
        config: S3ClientConfig,
    ): S3Client = KtorS3Client(
        httpClient = httpClient.client,
        config = config,
    )
}
