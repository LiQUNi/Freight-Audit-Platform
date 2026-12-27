package com.example.freightaudit.auditremote;

/** audit 服务不可达或返回基础设施错误：facade 以 503 关闭，禁止回退写宿主库。 */
public class AuditUnavailableException extends RuntimeException {
    public AuditUnavailableException(String message,Throwable cause){super(message,cause);}
    public AuditUnavailableException(String message){super(message);}
}
