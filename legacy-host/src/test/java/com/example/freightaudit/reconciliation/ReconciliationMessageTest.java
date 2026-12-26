package com.example.freightaudit.reconciliation;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReconciliationMessageTest {
    @Test void wireAllowlistRejectsImpersonationCoercionDuplicateKeysAndTrailingDocuments(){
        var m=new ReconciliationMessage(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),1,1);
        String valid=new String(m.bytes(),StandardCharsets.UTF_8);
        assertEquals(m,ReconciliationMessage.parse(m.bytes()));
        for(String invalid:new String[]{
            valid.replace("\"generation\":1","\"generation\":\"1\""),
            valid.replace("\"generation\":1","\"generation\":1.5"),
            valid.replace("\"generation\":1","\"generation\":0"),
            valid.replace("\"schemaVersion\":1","\"schemaVersion\":2"),
            valid.replace("\"generation\":1","\"generation\":1,\"generation\":2"),
            valid.substring(0,valid.length()-1)+",\"space\":\"user:forged\"}",
            valid+"{}", "[]", "null", "x".repeat(4097)
        })assertThrows(IllegalArgumentException.class,()->ReconciliationMessage.parse(invalid.getBytes(StandardCharsets.UTF_8)));
    }
}
