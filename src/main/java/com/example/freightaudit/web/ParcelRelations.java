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
    Map<String,Object> confirm(@RequestParam String name,@RequestParam String carrier,@RequestParam String contract,
            @RequestParam MultipartFile warehouse,@RequestParam MultipartFile bills,
            @RequestParam(defaultValue="") String confirmation){
        return service.confirm(name,carrier,contract,warehouse,bills,confirmation);
    }

    @GetMapping("/api/relations/{id}")
    Map<String,Object> detail(@PathVariable UUID id,@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="25") int limit){
        return service.detail(id,offset,limit);
    }
}
