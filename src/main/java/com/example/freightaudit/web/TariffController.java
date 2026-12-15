package com.example.freightaudit.web;

import com.example.freightaudit.ingestion.AuditStore;
import static com.example.freightaudit.Json.*;
import java.security.Principal;
import java.time.LocalDate;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.prepost.PreAuthorize;


import com.example.freightaudit.contract.TariffApplicationService;
import com.example.freightaudit.contract.TariffApplicationService.*;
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

    @PostMapping @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public Map<String,UUID> draft(@RequestBody Terms t){ return service.draft(t); }

    @PostMapping("/{id}/publish") @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    public Map<String,Boolean> publish(@PathVariable UUID id){ return service.publish(id); }
}
