package com.example.freightaudit.dispute.web;

import com.example.freightaudit.dispute.security.DisputeApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 稳定错误码与中文提示；拒绝/失联可诊断，不泄露 SQL 与堆栈。 */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log=LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(DisputeApiException.class)
    public ResponseEntity<Map<String,Object>> contract(DisputeApiException failure){
        var body=new LinkedHashMap<String,Object>();
        body.put("code",failure.code());
        body.put("message",failure.getMessage());
        if(failure.detail()!=null)body.put("detail",failure.detail());
        return ResponseEntity.status(failure.status()).body(body);
    }
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String,Object>> missing(MissingRequestHeaderException failure){
        return ResponseEntity.badRequest().body(Map.of("code","VALIDATION_FAILED",
            "message","请求缺少必要字段："+failure.getHeaderName()));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String,Object>> invalid(IllegalArgumentException failure){
        return ResponseEntity.badRequest().body(Map.of("code","VALIDATION_FAILED",
            "message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(com.example.freightaudit.dispute.security.AccessDeniedException.class)
    public ResponseEntity<Map<String,Object>> denied(com.example.freightaudit.dispute.security.AccessDeniedException failure){
        return ResponseEntity.status(403).body(Map.of("code","ACTION_DENIED",
            "message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String,Object>> conflict(IllegalStateException failure){
        return ResponseEntity.status(409).body(Map.of("code","INVALID_STATE",
            "message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(java.util.ConcurrentModificationException.class)
    public ResponseEntity<Map<String,Object>> version(java.util.ConcurrentModificationException failure){
        return ResponseEntity.status(409).body(Map.of("code","VERSION_CONFLICT",
            "message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(org.springframework.dao.EmptyResultDataAccessException.class)
    public ResponseEntity<Map<String,Object>> missingRow(){
        return ResponseEntity.status(404).body(Map.of("code","NOT_FOUND","message","记录不存在"));
    }
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    public ResponseEntity<Map<String,Object>> database(org.springframework.dao.DataAccessException failure){
        log.error("dispute 数据库访问失败",failure);
        return ResponseEntity.internalServerError().body(Map.of("code","INTERNAL_ERROR",
            "message","服务内部错误，请稍后重试"));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> unexpected(Exception failure){
        log.error("dispute 内部接口未处理异常",failure);
        return ResponseEntity.internalServerError().body(Map.of("code","INTERNAL_ERROR",
            "message","服务内部错误，请稍后重试"));
    }
}
