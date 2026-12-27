package com.example.freightaudit.audit.document;

/** document 服务不可达或返回基础设施错误：facade 以 503 关闭，不回退到本地库。 */
public class RemoteCallException extends RuntimeException {
    public RemoteCallException(String message,Throwable cause){super(message,cause);}
    public RemoteCallException(String message){super(message);}
}
