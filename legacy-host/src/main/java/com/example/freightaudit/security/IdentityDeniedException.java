package com.example.freightaudit.security;

/** identity 明确拒绝：保留稳定 reasonCode 与 HTTP 状态，供页面/接口映射原语义。 */
public class IdentityDeniedException extends RuntimeException {
    private final int status;
    private final String code;
    public IdentityDeniedException(int status,String code,String message){
        super(message);this.status=status;this.code=code;
    }
    public int status(){return status;}
    public String code(){return code;}
}
