package com.example.freightaudit.web;

import com.example.freightaudit.dispute.CaseApplicationService;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** D04 endpoints: confirmed differences become cases that move through review and settlement. */
@RestController
public class Cases {
    private final CaseApplicationService service;
    public Cases(CaseApplicationService service){this.service=service;}

    @GetMapping("/api/cases")
    List<Map<String,Object>> cases(){return service.cases();}

    /** Independent compatible path: the legacy array above keeps its shape and size. */
    @GetMapping("/api/cases/search")
    Map<String,Object> search(@RequestParam(required=false) String status,@RequestParam(required=false) String source,
            @RequestParam(required=false) String tracking,@RequestParam(required=false) String q,
            @RequestParam(required=false) String updatedFrom,@RequestParam(required=false) String updatedTo,
            @RequestParam(required=false) String offset,@RequestParam(required=false) String limit){
        return service.search(com.example.freightaudit.dispute.CaseSearchQuery.parse(status,source,tracking,q,
                updatedFrom,updatedTo,offset,limit));
    }

    @GetMapping("/api/cases/eligible")
    List<Map<String,Object>> eligible(@RequestParam UUID input,@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="200") int limit){return service.eligible(input,offset,limit);}

    @GetMapping("/api/cases/{id}")
    Map<String,Object> detail(@PathVariable UUID id){return service.detail(id);}

    @PostMapping("/api/cases")
    Map<String,Object> create(@RequestParam UUID assessment,@RequestParam(required=false) BigDecimal amount,
            @RequestParam(required=false) String title,@RequestParam(defaultValue="") String reason){
        return service.create(assessment,amount,title,reason);
    }

    @PostMapping("/api/cases/{id}/update")
    Map<String,Object> update(@PathVariable UUID id,@RequestParam long version,
            @RequestParam(required=false) BigDecimal amount,@RequestParam(required=false) String title,
            @RequestParam(defaultValue="") String reason){
        return service.update(id,version,amount,title,reason);
    }

    @PostMapping("/api/cases/{id}/submit")
    Map<String,Object> submit(@PathVariable UUID id,@RequestParam long version){
        return service.submit(id,version);
    }

    @PostMapping("/api/cases/{id}/return")
    Map<String,Object> returnCase(@PathVariable UUID id,@RequestParam long version,@RequestParam String reason){
        return service.returnCase(id,version,reason);
    }

    @PostMapping("/api/cases/{id}/approve")
    Map<String,Object> approve(@PathVariable UUID id,@RequestParam long version){
        return service.approve(id,version);
    }

    @PostMapping("/api/cases/{id}/reopen")
    Map<String,Object> reopen(@PathVariable UUID id,@RequestParam long version,@RequestParam String reason){
        return service.reopenApproval(id,version,reason);
    }

    @PostMapping("/api/cases/{id}/register")
    Map<String,Object> register(@PathVariable UUID id,@RequestParam long version,@RequestParam String reference){
        return service.register(id,version,reference);
    }

    @PostMapping("/api/cases/{id}/cancel")
    Map<String,Object> cancel(@PathVariable UUID id,@RequestParam long version,@RequestParam String reason){
        return service.cancel(id,version,reason);
    }

    @PostMapping("/api/cases/{id}/decision")
    Map<String,Object> decision(@PathVariable UUID id,@RequestParam String reference,
            @RequestParam BigDecimal accepted,@RequestParam(defaultValue="") String note){
        return service.decision(id,reference,accepted,note);
    }

    @PostMapping("/api/cases/{id}/payments")
    Map<String,Object> payment(@PathVariable UUID id,@RequestParam String reference,
            @RequestParam BigDecimal amount,@RequestParam(defaultValue="") String note){
        return service.payment(id,reference,amount,note);
    }

    @PostMapping("/api/cases/{id}/reversals")
    Map<String,Object> reverse(@PathVariable UUID id,@RequestParam UUID entry,@RequestParam String reference,
            @RequestParam BigDecimal amount,@RequestParam(defaultValue="") String note){
        return service.reverse(id,entry,reference,amount,note);
    }

    @PostMapping("/api/cases/{id}/close")
    Map<String,Object> close(@PathVariable UUID id,@RequestParam long version,@RequestParam(defaultValue="") String reason){
        return service.close(id,version,reason);
    }
}
