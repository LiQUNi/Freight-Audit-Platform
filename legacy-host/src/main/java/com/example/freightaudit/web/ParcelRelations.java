package com.example.freightaudit.web;

import com.example.freightaudit.ingestion.ParcelRelationImportService;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** D02 endpoints: relation input preview/confirmation and the recalculation detail. */
@RestController
public class ParcelRelations {
    private final ParcelRelationImportService service;
    public ParcelRelations(ParcelRelationImportService service){this.service=service;}

    @GetMapping("/api/relations")
    List<Map<String,Object>> inputs(){return service.inputs();}

    @GetMapping("/api/relations/contracts")
    List<Map<String,Object>> contracts(){return service.contracts();}

    @PostMapping("/api/relations/preview")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    Map<String,Object> preview(@RequestParam String carrier,@RequestParam String contract,
            @RequestParam MultipartFile warehouse,@RequestParam MultipartFile bills){
        return service.preview(carrier,contract,warehouse,bills);
    }

    @PostMapping("/api/relations/import")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    org.springframework.http.ResponseEntity<Map<String,Object>> confirm(@RequestParam String name,@RequestParam String carrier,@RequestParam String contract,
            @RequestParam MultipartFile warehouse,@RequestParam MultipartFile bills,
            @RequestParam(defaultValue="") String confirmation){
        var result=service.confirm(name,carrier,contract,warehouse,bills,confirmation);
        return org.springframework.http.ResponseEntity.status(Boolean.TRUE.equals(result.get("duplicate"))?200:202).body(result);
    }

    @GetMapping("/api/relations/{id}")
    Map<String,Object> detail(@PathVariable UUID id,@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="25") int limit){
        return service.detail(id,offset,limit);
    }

    @PostMapping("/api/relations/adjustments/{id}/confirm")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    Map<String,Object> confirmAdjustment(@PathVariable UUID id,@RequestParam(required=false) UUID target,
            @RequestParam(defaultValue="") String reason){
        return service.confirmAdjustment(id,target,reason);
    }

    @PostMapping("/api/relations/adjustments/{id}/reject")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    Map<String,Object> rejectAdjustment(@PathVariable UUID id,@RequestParam String reason){
        return service.rejectAdjustment(id,reason);
    }

    @PostMapping("/api/relations/duplicates/{revision}/review")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS','REVIEWER')")
    Map<String,Object> reviewDuplicate(@PathVariable UUID revision,@RequestParam String decision,
            @RequestParam(required=false) UUID canonical,@RequestParam String reason){
        return service.reviewDuplicate(revision,decision,canonical,reason);
    }

    @PostMapping("/api/relations/{id}/recalculate")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    Map<String,Object> recalculate(@PathVariable UUID id){
        return service.recalculate(id);
    }

    @GetMapping("/api/relations/runs/{run}")
    Map<String,Object> run(@PathVariable UUID run){return service.runStatus(run);}

    @PostMapping("/api/relations/runs/{run}/resume")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    Map<String,Object> resume(@PathVariable UUID run){return service.resume(run);}

    @PostMapping("/api/relations/runs/{run}/cancel")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    Map<String,Object> cancel(@PathVariable UUID run){return service.cancel(run);}
}
