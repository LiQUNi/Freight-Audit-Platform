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
    @ExceptionHandler(com.example.freightaudit.audit.security.AccessDeniedException.class)
    public ResponseEntity<Map<String,Object>> denied(com.example.freightaudit.audit.security.AccessDeniedException failure){
        return ResponseEntity.status(403).body(Map.of("code","ACTION_DENIED",
            "message",String.valueOf(failure.getMessage())));
    }
    /** 未发布/状态已变化/并发改写：保持 409，不部分提交。 */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String,Object>> conflict(IllegalStateException failure){
        return ResponseEntity.status(409).body(Map.of("code","INVALID_STATE",
            "message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(java.util.ConcurrentModificationException.class)
    public ResponseEntity<Map<String,Object>> version( java.util.ConcurrentModificationException failure){
        return ResponseEntity.status(409).body(Map.of("code","VERSION_CONFLICT",
            "message",String.valueOf(failure.getMessage())));
    }
    @ExceptionHandler(org.springframework.dao.EmptyResultDataAccessException.class)
    public ResponseEntity<Map<String,Object>> missing(){
        return ResponseEntity.status(404).body(Map.of("code","NOT_FOUND","message","记录不存在"));
    }
    /** 源事实/工作空间竞争沿用宿主 409 语义：P0206 源事实更新中，P0207 复算提交中。 */
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    public ResponseEntity<Map<String,Object>> sourceConflict(org.springframework.dao.DataAccessException failure){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause())
            if(cause instanceof java.sql.SQLException sql){
                if("P0207".equals(sql.getSQLState()))
                    return ResponseEntity.status(409).body(Map.of("code","SOURCE_CONFLICT",
                        "message","当前工作空间正在提交复算，请稍后重试"));
                if("P0206".equals(sql.getSQLState()))
                    return ResponseEntity.status(409).body(Map.of("code","SOURCE_CONFLICT",
                        "message","相关源事实正在更新或复算，请待完成或取消后重试"));
            }
        log.error("audit 数据库访问失败",failure);
        return ResponseEntity.internalServerError().body(Map.of("code","INTERNAL_ERROR","message","服务内部错误，请稍后重试"));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,Object>> unexpected(Exception failure){
        log.error("audit 内部接口未处理异常",failure);
        return ResponseEntity.internalServerError().body(Map.of("code","INTERNAL_ERROR",
            "message","服务内部错误，请稍后重试"));
    }
}
