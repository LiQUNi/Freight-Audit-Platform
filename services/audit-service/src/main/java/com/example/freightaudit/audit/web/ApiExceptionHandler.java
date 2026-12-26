package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.security.AuditApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 稳定错误码与中文提示；拒绝/失联可诊断，不泄露 SQL 或堆栈。 */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger log=LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(AuditApiException.class)
    public ResponseEntity<Map<String,Object>> contract(AuditApiException failure){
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
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> unexpected(Exception failure){
        log.error("audit 内部接口未处理异常",failure);
        return ResponseEntity.internalServerError().body(Map.of("code","INTERNAL_ERROR",
            "message","服务内部错误，请稍后重试"));
    }
}
