package com.example.freightaudit.boundary;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;

/**
 * 文档接收边界：上传受理、状态、取消只经该端口。
 * V3-01 为同进程本地适配；V3-02 由 document 服务实现，不改变错误与幂等语义。
 */
public interface DocumentIntake {
    record Receipt(String kind,String filename,String mediaType,long size,String sha256,Path content) {}

    Map<String,Object> receive(Receipt receipt,Map<String,Object> context) throws Exception;
    Map<String,Object> receiveImages(String kind,List<MultipartFile> files,Map<String,Object> context) throws Exception;
    Map<String,Object> status(UUID taskId);
    List<Map<String,Object>> recent();
    void cancel(UUID taskId);
}
