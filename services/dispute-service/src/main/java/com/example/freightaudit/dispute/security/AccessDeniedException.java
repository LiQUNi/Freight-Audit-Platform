package com.example.freightaudit.dispute.security;

/** 域内拒绝：由信封复核或业务角色校验抛出，映射为 403，不泄露内部细节。 */
public class AccessDeniedException extends RuntimeException {
    public AccessDeniedException(String message){super(message);}
}
