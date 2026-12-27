package com.example.freightaudit.dispute.security;

/** 契约错误：稳定 code、中文 message 与 HTTP 状态；调用方不得把拒绝/失联降级为放行。 */
public class DisputeApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Object detail;
    public DisputeApiException(int status,String code,String message){this(status,code,message,null);}
    public DisputeApiException(int status,String code,String message,Object detail){
        super(message);this.status=status;this.code=code;this.detail=detail;
    }
    public int status(){return status;}
    public String code(){return code;}
    public Object detail(){return detail;}
    public static DisputeApiException validation(String message){return new DisputeApiException(400,"VALIDATION_FAILED",message);}
    public static DisputeApiException unauthenticated(String message){return new DisputeApiException(401,"UNAUTHENTICATED",message);}
    public static DisputeApiException denied(String message){return new DisputeApiException(403,"ACTION_DENIED",message);}
    public static DisputeApiException notFound(String message){return new DisputeApiException(404,"NOT_FOUND",message);}
    /** 状态不允许/金额越界/资格不符：保持宿主原 400/409 语义中的业务拒绝。 */
    public static DisputeApiException invalidState(String message){return new DisputeApiException(400,"INVALID_STATE",message);}
    public static DisputeApiException conflict(String message){return new DisputeApiException(409,"CONFLICT",message);}
    public static DisputeApiException versionConflict(String message){return new DisputeApiException(409,"VERSION_CONFLICT",message);}
    /** 准入被拒：同一义务已有生效许可或源版本变化。 */
    public static DisputeApiException held(String message){return new DisputeApiException(409,"CLAIM_HELD",message);}
    public static DisputeApiException stale(String message){return new DisputeApiException(409,"SOURCE_VERSION_CONFLICT",message);}
    /** audit/identity 不可达：关闭动作，返回可重试提示。 */
    public static DisputeApiException unavailable(String message){return new DisputeApiException(503,"DISPUTE_UNAVAILABLE",message);}
    /** 上游服务以业务语义拒绝（保留原文案与状态）。 */
    public static DisputeApiException upstream(int status,String code,String message,Object detail){
        return new DisputeApiException(status,code,message,detail);
    }
}
