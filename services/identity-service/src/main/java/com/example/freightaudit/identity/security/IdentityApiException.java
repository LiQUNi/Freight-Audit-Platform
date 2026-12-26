package com.example.freightaudit.identity.security;

/** 契约错误：稳定 code、中文 message 与 HTTP 状态；调用方不得回退到本地缓存授权。 */
public class IdentityApiException extends RuntimeException {
    private final int status;
    private final String code;
    public IdentityApiException(int status,String code,String message){super(message);this.status=status;this.code=code;}
    public int status(){return status;}
    public String code(){return code;}
    public static IdentityApiException validation(String message){return new IdentityApiException(400,"VALIDATION_FAILED",message);}
    public static IdentityApiException denied(String message){return new IdentityApiException(403,"ACTION_REVOKED",message);}
    public static IdentityApiException unauthenticated(String message){return new IdentityApiException(401,"UNAUTHENTICATED",message);}
    public static IdentityApiException duplicate(String message){return new IdentityApiException(409,"DUPLICATE_REQUEST",message);}
    public static IdentityApiException spaceMismatch(String message){return new IdentityApiException(409,"SPACE_MISMATCH",message);}
    public static IdentityApiException roleChanged(String message){return new IdentityApiException(409,"ROLE_CHANGED",message);}
    public static IdentityApiException accountDisabled(String message){return new IdentityApiException(403,"ACCOUNT_DISABLED",message);}
    public static IdentityApiException membershipRemoved(String message){return new IdentityApiException(403,"MEMBERSHIP_REMOVED",message);}
    public static IdentityApiException actionNotAllowed(String message){return new IdentityApiException(403,"ACTION_NOT_ALLOWED",message);}
    public static IdentityApiException badCredentials(String message){return new IdentityApiException(401,"BAD_CREDENTIALS",message);}
    public static IdentityApiException unavailable(String message){return new IdentityApiException(503,"IDENTITY_UNAVAILABLE",message);}
}
