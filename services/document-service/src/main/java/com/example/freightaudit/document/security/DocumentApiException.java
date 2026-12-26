package com.example.freightaudit.document.security;

/** 契约错误：稳定 code、中文 message 与 HTTP 状态；调用方不得回退到本地缓存授权。 */
public class DocumentApiException extends RuntimeException {
    private final int status;
    private final String code;
    public DocumentApiException(int status,String code,String message){super(message);this.status=status;this.code=code;}
    public int status(){return status;}
    public String code(){return code;}
    public static DocumentApiException validation(String message){return new DocumentApiException(400,"VALIDATION_FAILED",message);}
    public static DocumentApiException fileLimit(String message){return new DocumentApiException(413,"FILE_LIMIT",message);}
    public static DocumentApiException queueFull(String message){return new DocumentApiException(503,"QUEUE_FULL",message);}
    public static DocumentApiException notFound(String message){return new DocumentApiException(404,"RESOURCE_NOT_FOUND",message);}
    public static DocumentApiException denied(String message){return new DocumentApiException(403,"ACTION_REVOKED",message);}
    public static DocumentApiException unauthenticated(String message){return new DocumentApiException(401,"UNAUTHENTICATED",message);}
    public static DocumentApiException duplicate(String message){return new DocumentApiException(409,"DUPLICATE_REQUEST",message);}
    public static DocumentApiException identityUnavailable(String message){return new DocumentApiException(503,"IDENTITY_UNAVAILABLE",message);}
}
