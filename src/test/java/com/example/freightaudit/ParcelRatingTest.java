package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.reconciliation.ParcelRating;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** D02: deterministic boundary, unit, rounding and peak-base checks. */
class ParcelRatingTest {
    private static ContractTerms terms(int firstGrams,int stepGrams,int firstCents,int stepCents,int remoteFee,
            int peakBps,String peakBase,String peakMode){
        return new ContractTerms("CN","C1",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),5000,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            firstGrams,stepGrams,firstCents,stepCents,true,"偏远地区以承运商公布清单为准",remoteFee,peakBps,peakBase,peakMode,
            ContractTerms.ROUNDING,null);
    }
    private static ParcelRating.Facts facts(int grams,int length,int width,int height,boolean remote,boolean cancelled){
        return new ParcelRating.Facts(BigDecimal.valueOf(grams),BigDecimal.valueOf(length),BigDecimal.valueOf(width),
            BigDecimal.valueOf(height),remote,cancelled);
    }
    private static int cents(ParcelRating.Result result,String fee){
        return result.obligations().stream().filter(o->o.feeCode().equals(fee)).findFirst().orElseThrow().amountCents();
    }

    @Test void bundledPeakMatchesTheFrozenExample(){
        var result=ParcelRating.rate(terms(500,100,5600,400,1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED),facts(500,10,10,10,true,false));
        assertEquals(6048,cents(result,"BASE"));
        assertEquals(2,result.obligations().size());
        assertEquals(1200,cents(result,"REMOTE"));
        assertEquals(7248,result.totalCents());
    }
    @Test void separatePeakIsItsOwnObligation(){
        var result=ParcelRating.rate(terms(500,100,5600,400,1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_SEPARATE),facts(500,10,10,10,false,false));
        assertEquals(5600,cents(result,"BASE"));
        assertEquals(448,cents(result,"PEAK"));
        assertEquals(6048,result.totalCents());
        assertTrue(result.obligations().stream().noneMatch(o->o.feeCode().equals("REMOTE")));
    }
    @Test void peakBaseIncludesAuthorizedRemote(){
        var result=ParcelRating.rate(terms(500,100,5600,400,1200,800,
            ContractTerms.PEAK_WEIGHT_PLUS_REMOTE,ContractTerms.PEAK_SEPARATE),facts(500,10,10,10,true,false));
        assertEquals(544,cents(result,"PEAK"));
        assertEquals(1200,cents(result,"REMOTE"));
        assertEquals(5600+544+1200,result.totalCents());
    }
    @Test void weightBoundariesUseCeilingStepsAndVolumetricWeight(){
        var bundled=terms(500,100,2800,400,0,0,ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED);
        assertEquals(2800,cents(ParcelRating.rate(bundled,facts(500,1,1,1,false,false)),"BASE"));
        assertEquals(3200,cents(ParcelRating.rate(bundled,facts(501,1,1,1,false,false)),"BASE"));
        assertEquals(3600,cents(ParcelRating.rate(bundled,facts(601,1,1,1,false,false)),"BASE"));
        // 30x20x10 cm at divisor 5000 is 1200 g, which dominates the 620 g scale weight.
        var volumetric=ParcelRating.rate(bundled,facts(620,30,20,10,false,false));
        assertEquals(0,new BigDecimal("1200").compareTo(volumetric.chargeableGrams()));
        assertEquals(5600,cents(volumetric,"BASE"));
    }
    @Test void cancelledLabelHasNoObligation(){
        var result=ParcelRating.rate(terms(500,100,5600,400,1200,800,
            ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED),facts(500,10,10,10,true,true));
        assertTrue(result.obligations().isEmpty());
        assertEquals(0,result.totalCents());
        assertTrue(result.text().contains("已取消"));
    }
    @Test void invalidParametersAreRejected(){
        var zeroDivisor=new ContractTerms("CN","C1",ContractTerms.ROUTE,ContractTerms.SERVICE,ContractTerms.CURRENCY,
            LocalDate.of(2026,1,1),LocalDate.of(2026,12,31),0,ContractTerms.DIMENSION_UNIT,ContractTerms.WEIGHT_UNIT,
            500,100,5600,400,false,"",0,800,ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED,
            ContractTerms.ROUNDING,null);
        assertThrows(IllegalArgumentException.class,()->ParcelRating.rate(zeroDivisor,facts(500,10,10,10,false,false)));
        var unauthorisedFee=terms(500,100,5600,400,0,10001,ContractTerms.PEAK_WEIGHT_SUBTOTAL,ContractTerms.PEAK_BUNDLED);
        assertThrows(IllegalArgumentException.class,()->ParcelRating.rate(unauthorisedFee,facts(500,10,10,10,false,false)));
    }
}
