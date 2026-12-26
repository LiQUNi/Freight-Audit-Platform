package com.example.freightaudit.authority;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** document 的 ExtractionReady 交付入口：先验签再幂等消费，响应确认后才允许积极推进交接状态。 */
@RestController
@RequestMapping("/internal/document-events")
public class InternalDocumentEvents {
    private final DocumentEventInbox inbox;
    public InternalDocumentEvents(DocumentEventInbox inbox){this.inbox=inbox;}

    @PostMapping
    public ResponseEntity<Map<String,Object>> receive(@RequestBody(required=false) byte[] body,
            @RequestHeader(value="X-Document-Signature",required=false) String signature){
        try{
            return ResponseEntity.ok(inbox.receive(body,signature));
        }catch(InternalCallException failure){
            return ResponseEntity.status(failure.status()).body(Map.of("status","REJECTED",
                "reasonCode",failure.code(),"message",failure.getMessage()));
        }
    }
}
