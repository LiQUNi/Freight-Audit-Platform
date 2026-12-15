package com.example.freightaudit.web;

import static com.example.freightaudit.Json.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;


import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.contract.TariffApplicationService;
@RestController
@RequestMapping("/api/tariffs")
public class TariffController {
    private final TariffApplicationService service;
    public TariffController(TariffApplicationService service){this.service=service;}

    @GetMapping
    public List<Map<String,Object>> list(){ return service.list(); }

    @GetMapping("/{id}/evidence")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> evidence(@PathVariable UUID id){return service.reviewDetails(id);}

    @PostMapping("/{id}/evidence")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','REVIEWER')")
    public Map<String,UUID> review(@PathVariable UUID id,@RequestBody com.example.freightaudit.contract.ContractFieldEvidence.Review review){return service.review(id,review);}

    @PostMapping @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,UUID> draft(@RequestBody ContractTerms.Request request){ return service.draft(request); }

    @PostMapping("/{id}/revisions") @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,UUID> revise(@PathVariable UUID id,@RequestBody ContractTerms.Request request){ return service.revise(id,request); }

    @PostMapping("/{id}/submit") @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Boolean> submit(@PathVariable UUID id){ return service.submit(id); }

    @PostMapping("/{id}/approve") @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Boolean> approve(@PathVariable UUID id){ return service.approve(id); }

    @PostMapping("/{id}/return") @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER')")
    public Map<String,Boolean> returnToDraft(@PathVariable UUID id,@RequestBody TariffApplicationService.ReturnRequest request){ return service.returnToDraft(id,request); }

    @PostMapping("/{id}/publish") @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Map<String,Boolean> publish(@PathVariable UUID id){ return service.publish(id); }

    @PostMapping("/{id}/withdraw") @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Map<String,Boolean> withdraw(@PathVariable UUID id){ return service.withdraw(id); }
}
