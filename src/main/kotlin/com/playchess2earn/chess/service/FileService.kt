package com.playchess2earn.chess.service

import org.springframework.web.multipart.MultipartFile

interface FileService {
    fun uploadFile(file: MultipartFile): String
    fun deleteFile(fileName: String)
    fun getFileUrl(fileName: String): String
}