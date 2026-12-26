package com.example.freightaudit.authority;

/** 内部端点错误：保留 HTTP 状态与机器可读原因，便于 document 区分撤权与不可达。 */
public class InternalCallException extends RuntimeException {
    private final int status;
    private final String code;
    public InternalCallException(int status,String code,String message){super(message);this.status=status;this.code=code;}
    public int status(){return status;}
    public String code(){return code;}
}
