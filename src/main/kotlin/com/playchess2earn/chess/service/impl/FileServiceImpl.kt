package com.playchess2earn.chess.service.impl

import com.google.cloud.storage.Acl
import com.google.cloud.storage.BlobId
import com.google.cloud.storage.BlobInfo
import com.google.cloud.storage.Storage
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.service.FileService
import lombok.SneakyThrows
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.multipart.MultipartFile
import java.util.*

@Service
class FileServiceImpl(
    @Value("\${gcp.bucket.name}") private val bucketName: String,
    private val storage: Storage,
) : FileService {
    @SneakyThrows
    override fun uploadFile(file: MultipartFile): String {
        if (file.originalFilename == null) {
            throw ApiException(HttpStatus.BAD_REQUEST.value(), "No file name")
        }

        val blobId = BlobId.of(bucketName, UUID.randomUUID().toString())
        val blobInfo = BlobInfo.newBuilder(blobId).setContentType(file.contentType)
            .setAcl(listOf(Acl.of(Acl.User.ofAllUsers(), Acl.Role.READER))).build()
        val blob = storage.create(blobInfo, file.bytes)

        return blob.blobId.name
    }

    override fun deleteFile(fileName: String) {
        val blob = storage[bucketName, fileName]

        blob.delete()
    }

    override fun getFileUrl(fileName: String): String {
        val host = storage.options.host

        return "$host/$bucketName/$fileName"
    }
}