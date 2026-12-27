package com.example.freightaudit.disputeremote;

/** dispute 服务不可达或返回基础设施错误：facade 以 503 关闭，禁止回退写宿主库。 */
public class DisputeUnavailableException extends RuntimeException {
    public DisputeUnavailableException(String message,Throwable cause){super(message,cause);}
    public DisputeUnavailableException(String message){super(message);}
}
