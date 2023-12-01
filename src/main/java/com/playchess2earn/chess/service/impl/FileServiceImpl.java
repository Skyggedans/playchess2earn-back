package com.playchess2earn.chess.service.impl;

import com.google.cloud.storage.Acl;
import com.google.cloud.storage.Blob;
import com.google.cloud.storage.BlobId;
import com.google.cloud.storage.BlobInfo;
import com.google.cloud.storage.Storage;
import com.playchess2earn.chess.service.FileService;
import lombok.SneakyThrows;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@Service
public class FileServiceImpl implements FileService {

    @Value("${gcp.bucket.name}")
    private String bucketName;

    @Autowired
    private Storage storage;

    @SneakyThrows
    @Override
    public String uploadFile(MultipartFile file) {
        if (file.getOriginalFilename() == null) {
            return null;
        }
        BlobId blobId = BlobId.of(bucketName, UUID.randomUUID().toString());
        BlobInfo blobInfo = BlobInfo
                .newBuilder(blobId)
                .setContentType(file.getContentType())
                .setAcl(List.of(Acl.of(Acl.User.ofAllUsers(), Acl.Role.READER)))
                .build();

        Blob blob = storage.create(blobInfo, file.getBytes());
        return blob.getBlobId().getName();
    }

    @Override
    public void deleteFile(String fileName) {
        Blob blob = storage.get(bucketName, fileName);
        blob.delete();
    }

    @Override
    public String getFileUrl(String fileName) {
        String host = storage.getOptions().getHost();
        return host + "/" + bucketName + "/" + fileName;
    }

}
