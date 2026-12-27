package com.example.freightaudit.disputeremote;

/** dispute 以非 2xx 回复业务拒绝：宿主保留真实状态码与提示，不构造本地结果。 */
public class DisputeDeniedException extends RuntimeException {
    private final int status;
    public DisputeDeniedException(int status,String message){super(message);this.status=status;}
    public int status(){return status;}
}
