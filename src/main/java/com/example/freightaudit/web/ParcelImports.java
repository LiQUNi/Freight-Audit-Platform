package com.example.freightaudit.web;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.AuditStore;
import com.example.freightaudit.reconciliation.TrackingId;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;


import com.example.freightaudit.ingestion.ParcelImportApplicationService;
@RestController
@PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
public class ParcelImports {
    private final ParcelImportApplicationService service;
    public ParcelImports(ParcelImportApplicationService service){this.service=service;}

    @GetMapping("/templates/{kind}")
    ResponseEntity<String> template(@PathVariable String kind){ return service.template(kind); }

    @PostMapping("/parcel/import")
    Map<String,Object> upload(@RequestParam String name,@RequestParam String carrier,@RequestParam String contract,
        @RequestParam int divisor,@RequestParam(required=false) MultipartFile rates,@RequestParam MultipartFile warehouse,
        @RequestParam MultipartFile bills,@RequestParam(defaultValue="") String confirmation,java.security.Principal actor)throws IOException{ return service.upload(name,carrier,contract,divisor,rates,warehouse,bills,confirmation,actor); }
}
