package com.example.freightaudit.web;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.security.access.AccessDeniedException;

@RestControllerAdvice
public class ErrorAdvice {
    private ResponseEntity<?> response(int status,String detail,jakarta.servlet.http.HttpServletRequest request){
        String accept=Objects.toString(request.getHeader("Accept"),"");
        if(accept.contains("text/html")){
            String safe=org.springframework.web.util.HtmlUtils.htmlEscape(detail);
            return ResponseEntity.status(status).contentType(org.springframework.http.MediaType.TEXT_HTML).body(
                "<!doctype html><html lang=\"zh-CN\"><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>操作未完成</title><link rel=\"stylesheet\" href=\"/css/app.css\"><main><h1>操作未完成</h1><p role=\"alert\">"+
                safe+"</p><p>请返回后检查资料再提交。</p><a href=\"/upload\">返回导入页面</a> · <a href=\"/\">返回工作台</a></main></html>");
        }
        return ResponseEntity.status(status).body(Map.of("detail",detail));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<?> bad(IllegalArgumentException error,jakarta.servlet.http.HttpServletRequest request) { return response(400,Objects.toString(error.getMessage(),"输入无效"),request); }
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<?> unavailable(IllegalStateException error,jakarta.servlet.http.HttpServletRequest request) { return response(503,Objects.toString(error.getMessage(),"服务未就绪"),request); }
    @ExceptionHandler(com.example.freightaudit.document.RemoteCallException.class)
    ResponseEntity<?> remoteUnavailable(com.example.freightaudit.document.RemoteCallException error,jakarta.servlet.http.HttpServletRequest request) { return response(503,Objects.toString(error.getMessage(),"document 服务不可达"),request); }
    @ExceptionHandler(com.example.freightaudit.document.RemoteDeniedException.class)
    ResponseEntity<?> remoteDenied(com.example.freightaudit.document.RemoteDeniedException error,jakarta.servlet.http.HttpServletRequest request) { return response(error.status(),Objects.toString(error.getMessage(),"document 拒绝了本次操作"),request); }
    @ExceptionHandler(com.example.freightaudit.auditremote.AuditUnavailableException.class)
    ResponseEntity<?> auditUnavailable(com.example.freightaudit.auditremote.AuditUnavailableException error,jakarta.servlet.http.HttpServletRequest request) {
        return response(503,Objects.toString(error.getMessage(),"audit 服务不可用，请稍后重试"),request);
    }
    @ExceptionHandler(com.example.freightaudit.auditremote.AuditDeniedException.class)
    ResponseEntity<?> auditDenied(com.example.freightaudit.auditremote.AuditDeniedException error,jakarta.servlet.http.HttpServletRequest request) {
        return response(error.status(),Objects.toString(error.getMessage(),"audit 拒绝了本次操作"),request);
    }
    @ExceptionHandler(com.example.freightaudit.disputeremote.DisputeUnavailableException.class)
    ResponseEntity<?> disputeUnavailable(com.example.freightaudit.disputeremote.DisputeUnavailableException error,jakarta.servlet.http.HttpServletRequest request) {
        return response(503,Objects.toString(error.getMessage(),"dispute 服务不可用，请稍后重试"),request);
    }
    @ExceptionHandler(com.example.freightaudit.disputeremote.DisputeDeniedException.class)
    ResponseEntity<?> disputeDenied(com.example.freightaudit.disputeremote.DisputeDeniedException error,jakarta.servlet.http.HttpServletRequest request) {
        return response(error.status(),Objects.toString(error.getMessage(),"dispute 拒绝了本次操作"),request);
    }
    @ExceptionHandler(ConcurrentModificationException.class)
    ResponseEntity<?> conflict(ConcurrentModificationException error) { return ResponseEntity.status(409).body(Map.of("detail",error.getMessage())); }
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ResponseEntity<?> sourceConflict(org.springframework.dao.DataAccessException error,jakarta.servlet.http.HttpServletRequest request){
        for(Throwable cause=error;cause!=null;cause=cause.getCause())
            if(cause instanceof java.sql.SQLException sql&&"P0207".equals(sql.getSQLState()))
                return response(409,"当前工作空间正在提交复算，请稍后重试",request);
        for(Throwable cause=error;cause!=null;cause=cause.getCause())
            if(cause instanceof java.sql.SQLException sql&&"P0206".equals(sql.getSQLState()))
                return response(409,"相关源事实正在更新或复算，请待完成或取消后重试",request);
        throw error;
    }
    @ExceptionHandler(EmptyResultDataAccessException.class)
    ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("detail","记录不存在")); }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooLarge(jakarta.servlet.http.HttpServletRequest request) { return response(413,"文件超过允许大小",request); }
    @ExceptionHandler(com.example.freightaudit.security.IdentityUnavailableException.class)
    ResponseEntity<?> identityUnavailable(com.example.freightaudit.security.IdentityUnavailableException error,
            jakarta.servlet.http.HttpServletRequest request) {
        return response(503,Objects.toString(error.getMessage(),"身份服务不可用，请稍后重试"),request);
    }
    @ExceptionHandler(com.example.freightaudit.security.IdentityDeniedException.class)
    ResponseEntity<?> identityDenied(com.example.freightaudit.security.IdentityDeniedException error,
            jakarta.servlet.http.HttpServletRequest request) {
        return response(error.status(),Objects.toString(error.getMessage(),"身份服务拒绝了本次操作"),request);
    }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<?> forbidden() { return ResponseEntity.status(403).body(Map.of("detail","当前用户无权执行此操作")); }
}
