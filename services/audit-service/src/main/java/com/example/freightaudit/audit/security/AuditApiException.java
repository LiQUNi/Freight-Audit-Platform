package com.example.freightaudit.audit.security;

/** 契约错误：稳定 code、中文 message 与 HTTP 状态；调用方不得把拒绝/失联降级为放行。 */
public class AuditApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Object detail;
    public AuditApiException(int status,String code,String message){this(status,code,message,null);}
    public AuditApiException(int status,String code,String message,Object detail){
        super(message);this.status=status;this.code=code;this.detail=detail;
    }
    public int status(){return status;}
    public String code(){return code;}
    public Object detail(){return detail;}
    public static AuditApiException validation(String message){return new AuditApiException(400,"VALIDATION_FAILED",message);}
    public static AuditApiException unauthenticated(String message){return new AuditApiException(401,"UNAUTHENTICATED",message);}
    public static AuditApiException denied(String message){return new AuditApiException(403,"ACTION_DENIED",message);}
    public static AuditApiException notFound(String message){return new AuditApiException(404,"NOT_FOUND",message);}
    /** 资格缺失/未发布/非 CNY/无正差额：保持原业务 409 语义。 */
    public static AuditApiException notEligible(String message){return new AuditApiException(409,"CLAIM_NOT_ELIGIBLE",message);}
    /** 同一义务已有其他有效许可。 */
    public static AuditApiException held(String message){return new AuditApiException(409,"CLAIM_HELD",message);}
    /** 许可已释放/过期，必须重新取得资格。 */
    public static AuditApiException inactive(String message){return new AuditApiException(409,"CLAIM_INACTIVE",message);}
    /** 获取后源事实版本变化：要求重新确认资格。 */
    public static AuditApiException versionConflict(long current){return new AuditApiException(409,"SOURCE_VERSION_CONFLICT","源事实版本已变化，请重新取得资格",java.util.Map.of("sourceVersion",current));}
    /** 源事实写入被生效中的许可拒绝（保持原 409 语义，不部分提交）。 */
    public static AuditApiException sourceConflict(String message){return new AuditApiException(409,"SOURCE_CONFLICT",message);}
    public static AuditApiException unavailable(String message){return new AuditApiException(503,"AUDIT_UNAVAILABLE",message);}
}
