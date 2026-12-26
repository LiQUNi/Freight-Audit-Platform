package com.example.freightaudit.security;

/** identity 服务不可达/未配置：调用方必须关闭当前动作（503），不得回退到本地缓存或本地身份表。 */
public class IdentityUnavailableException extends RuntimeException {
    public IdentityUnavailableException(String message){super(message);}
    public IdentityUnavailableException(String message,Throwable cause){super(message,cause);}
}
