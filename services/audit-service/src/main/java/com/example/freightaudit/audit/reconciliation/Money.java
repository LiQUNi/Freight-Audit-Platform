package com.example.freightaudit.audit.reconciliation;

import java.math.*;
import java.util.Objects;

public record Money(Currency currency,BigDecimal amount) {
    public enum Currency {CNY,USD}
    public Money {
        Objects.requireNonNull(currency,"金额必须有币种");Objects.requireNonNull(amount,"缺失金额不能当作零");
        amount=amount.setScale(2,RoundingMode.UNNECESSARY);
        if(amount.precision()>20)throw new IllegalArgumentException("金额超过支持精度");
    }
    public Money plus(Money other) {
        if(currency!=other.currency)throw new IllegalArgumentException("禁止跨币种相加");
        return new Money(currency,amount.add(other.amount));
    }
    public static Money cny(BigDecimal amount) {return new Money(Currency.CNY,amount);}
}
