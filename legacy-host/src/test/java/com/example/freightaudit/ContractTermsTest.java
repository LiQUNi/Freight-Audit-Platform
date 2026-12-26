package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import static com.example.freightaudit.Json.*;
import com.example.freightaudit.contract.ContractTerms;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContractTermsTest {
    static ContractTerms.Request request(Integer divisor,String rounding,Boolean remoteAuthorized,String condition,int fee){
        return new ContractTerms.Request("CN","C1","CN-US","STANDARD_PARCEL","CNY",
            LocalDate.of(2026,10,1),LocalDate.of(2026,10,31),divisor,"CM","G",
            500,100,2800,400,remoteAuthorized,condition,fee,800,
            "WEIGHT_SUBTOTAL","BUNDLED_IN_BASE",rounding,null);
    }
    static ContractTerms valid(){return request(5000,"STEP_CEIL_HALF_UP",false,"",0).toTerms();}

    @Test void missingOrUnsupportedParametersAreRejectedInsteadOfDefaulted(){
        assertThrows(IllegalArgumentException.class,()->request(null,"STEP_CEIL_HALF_UP",false,"",0).toTerms());
        assertThrows(IllegalArgumentException.class,()->request(5000,"ROUND_TOTAL_HALF_UP",false,"",0).toTerms());
        assertThrows(IllegalArgumentException.class,()->request(5000,"STEP_CEIL_HALF_UP",false,"",1200).toTerms());
        assertThrows(IllegalArgumentException.class,()->request(5000,"STEP_CEIL_HALF_UP",true,"",1200).toTerms());
        assertThrows(IllegalArgumentException.class,()->request(5000,"STEP_CEIL_HALF_UP",true,"偏远地区收取",1200).toTerms());
        assertThrows(IllegalArgumentException.class,()->new ContractTerms.Request("CN","C1","US-CN","STANDARD_PARCEL","CNY",
            LocalDate.of(2026,10,1),LocalDate.of(2026,10,31),5000,"CM","G",500,100,2800,400,false,"",0,800,
            "WEIGHT_SUBTOTAL","BUNDLED_IN_BASE","STEP_CEIL_HALF_UP",null).toTerms());
    }

    @Test void legacyTermsReadForDisplayButCannotBePublishedAgain(){
        var legacy=parse("""
            {"carrier":"CN","contract":"OLD","from":"2026-01-01","through":"2026-12-31","divisor":5000,
             "firstGrams":500,"stepGrams":100,"firstCents":2800,"stepCents":400,"remoteFeeCents":1200,"peakBps":800}
            """);
        var terms=ContractTerms.parse(legacy);
        assertEquals("CN-US",terms.route());assertEquals("STANDARD_PARCEL",terms.service());
        assertTrue(terms.remoteAuthorized());
        assertThrows(IllegalArgumentException.class,()->ContractTerms.require(legacy));
    }

    @Test void revisionDiffListsChangedFieldsFromThePreviousRevision(){
        var revised=new ContractTerms.Request("CN","C1","CN-US","STANDARD_PARCEL","CNY",
            LocalDate.of(2026,10,1),LocalDate.of(2026,10,31),5000,"CM","G",
            500,100,2900,400,true,"偏远地区且交运已确认授权时收取",1200,800,
            "WEIGHT_PLUS_AUTHORIZED_REMOTE","SEPARATE_LINE","STEP_CEIL_HALF_UP",null).toTerms();
        var changes=revised.differences(valid());
        assertEquals(List.of("firstCents","remoteAuthorized","remoteCondition","remoteFeeCents","peakBase","peakBillingMode"),
            changes.stream().map(x->x.get("field")).toList());
        assertEquals("2800",changes.get(0).get("from"));assertEquals("2900",changes.get(0).get("to"));
        assertEquals("STEP_CEIL_HALF_UP",revised.rounding());
    }
}
