package com.example.freightaudit.audit.document;

/** 远程 document 以非 2xx 回复业务拒绝：宿主保留真实状态码与提示，不构造本地候选。 */
public class RemoteDeniedException extends RuntimeException {
    private final int status;
    public RemoteDeniedException(int status,String message){super(message);this.status=status;}
    public int status(){return status;}
}
