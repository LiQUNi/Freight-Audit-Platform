package com.example.freightaudit.document.web;

import com.example.freightaudit.document.security.DocumentApiException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** 稳定错误码与中文提示；不泄露内部路径、SQL 或堆栈。 */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log=LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(DocumentApiException.class)
    public ResponseEntity<Map<String,Object>> contract(DocumentApiException failure){
        return ResponseEntity.status(failure.status()).body(Map.of("code",failure.code(),"message",failure.getMessage()));
    }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String,Object>> tooLarge(){
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
            .body(Map.of("code","FILE_LIMIT","message","上传内容超过服务受理上限"));
    }
    @ExceptionHandler({MissingServletRequestPartException.class,MissingRequestHeaderException.class})
    public ResponseEntity<Map<String,Object>> missing(Exception failure){
        return ResponseEntity.badRequest().body(Map.of("code","VALIDATION_FAILED","message","请求缺少必要字段："+failure.getMessage()));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,Object>> invalid(IllegalArgumentException failure){
        return ResponseEntity.badRequest().body(Map.of("code","VALIDATION_FAILED","message",String.valueOf(failure.getMessage())));
    }
    /** 模型/脱敏/隔离进程未就绪：与过渡单体一致按 503 关闭，保留人工录入路径。 */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String,Object>> unavailable(IllegalStateException failure){
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(Map.of("code","UNAVAILABLE","message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> unexpected(Exception failure){
        log.error("document 内部接口未处理异常",failure);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(Map.of("code","INTERNAL_ERROR","message","服务内部错误，请稍后重试"));
    }
}
