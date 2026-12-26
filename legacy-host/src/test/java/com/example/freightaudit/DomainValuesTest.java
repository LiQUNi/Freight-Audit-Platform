package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.reconciliation.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class DomainValuesTest {
    @Test void missingFractionalAndMixedCurrencyAmountsCannotBecomeValidMoney() {
        assertThrows(NullPointerException.class,()->Money.cny(null));
        assertThrows(ArithmeticException.class,()->Money.cny(new BigDecimal("0.001")));
        var cny=Money.cny(new BigDecimal("9.12"));
        assertEquals(new BigDecimal("10.00"),cny.plus(Money.cny(new BigDecimal("0.88"))).amount());
        assertThrows(IllegalArgumentException.class,()->cny.plus(new Money(Money.Currency.USD,BigDecimal.ONE)));
        assertThrows(IllegalArgumentException.class,()->Money.cny(new BigDecimal("1000000000000000000.00")));
    }
    @Test void explicitShipmentMeasuresRejectMissingAndNonPositiveFacts() {
        assertThrows(IllegalArgumentException.class,()->new ParcelMeasures.Grams(null));
        assertThrows(IllegalArgumentException.class,()->new ParcelMeasures.Grams(BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class,()->new ParcelMeasures.Centimeters(BigDecimal.ONE.negate()));
        assertEquals(new BigDecimal("500.001"),new ParcelMeasures.Grams(new BigDecimal("500.001")).value());
    }
}
