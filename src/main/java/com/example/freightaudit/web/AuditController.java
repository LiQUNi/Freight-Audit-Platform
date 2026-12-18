package com.example.freightaudit.web;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.batch.AuditBatch;
import com.example.freightaudit.dispute.DisputeService;
import com.example.freightaudit.security.DemoQuota;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.launch.JobOperator;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.commons.csv.*;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.io.StringWriter;
import java.time.*;
import java.util.*;


import com.example.freightaudit.ingestion.AuditApplicationService;
@Controller
public class AuditController {
    private final AuditApplicationService service;
    public AuditController(AuditApplicationService service){this.service=service;}

    @GetMapping("/login")
    String login(){ return service.login(); }

    @GetMapping("/health") @ResponseBody
    ResponseEntity<Map<String,Object>> health(){
        var body=service.health();
        return ResponseEntity.status("healthy".equals(body.get("status"))?HttpStatus.OK:HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }

    @GetMapping("/shipments/{run}/{tracking}")
    String detail(@PathVariable UUID run,@PathVariable String tracking,Model view,HttpServletRequest request){ return service.detail(run,tracking,view,request); }

    @PostMapping("/datasets/import") @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    String importFile(@RequestParam MultipartFile file,Principal user) throws Exception{ return service.importFile(file,user); }

    @PostMapping("/datasets/sample") @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    String sample(@RequestParam String kind,Principal user) throws Exception{ return service.sample(kind,user); }

    @PostMapping("/runs") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    String run(@RequestParam UUID datasetId,Principal user) throws Exception{ return service.run(datasetId,user); }

    @PostMapping("/runs/{id}/restart") @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    String restart(@PathVariable UUID id,Principal user) throws Exception{ return service.restart(id,user); }

    @GetMapping("/api/results/{run}") @ResponseBody
    List<?> results(@PathVariable UUID run){ return service.results(run); }

    @GetMapping("/api/results/{run}/page") @ResponseBody
    Map<String,Object> resultsPage(@PathVariable UUID run,@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="50") int limit,@RequestParam(defaultValue="") String q){ return service.resultsPage(run,offset,limit,q); }

    @GetMapping("/api/runs") @ResponseBody List<?> runs(){ return service.runs(); }

    @GetMapping("/api/datasets") @ResponseBody List<?> datasets(){ return service.datasets(); }

    @GetMapping("/api/session") @ResponseBody
    Map<String,String> session(org.springframework.security.web.csrf.CsrfToken token,Principal user){ return service.session(token,user); }

    @PostMapping("/api/generate-dispute") @ResponseBody @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    Map<String,Object> compatibleDispute(@RequestBody Map<String,Object> payload,HttpServletRequest http){ return service.compatibleDispute(payload,http); }

    @PostMapping("/datasets/csv") @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    String csv(@RequestParam UUID datasetId,@RequestParam String table,@RequestParam MultipartFile file,Principal actor) throws Exception{ return service.csv(datasetId,table,file,actor); }

    public static String safe(String text){ return AuditApplicationService.safe(text); }

    @PostMapping("/api/extract") @ResponseBody @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    Map<String,Object> extract(@RequestBody Map<String,String> request,Principal actor,HttpServletRequest http){ return service.extract(request,actor,http); }

    @PostMapping("/extract") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    String extractForm(@RequestParam(defaultValue="") String text,@RequestParam(required=false) MultipartFile file,Principal actor,Model view,HttpServletRequest http) throws Exception{ return service.extractForm(text,file,actor,view,http); }

    @PostMapping("/extract/{id}/ingest") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    String ingest(@PathVariable UUID id,@RequestParam UUID datasetId,@RequestParam(defaultValue="") String corrected,Principal user){ return service.ingest(id,datasetId,corrected,user); }

    @GetMapping("/extractions/{id}/source") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    ResponseEntity<byte[]> source(@PathVariable UUID id){ return service.source(id); }

    @GetMapping("/extractions/{id}") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    String savedExtraction(@PathVariable UUID id,Model view){ return service.savedExtraction(id,view); }

    @PostMapping("/cases/open") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    String open(@RequestParam UUID run,@RequestParam String tracking,Principal actor){ return service.open(run,tracking,actor); }

    @PostMapping("/cases/{id}/draft") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    String edit(@PathVariable UUID id,@RequestParam long version,@RequestParam String draft,Principal actor){ return service.edit(id,version,draft,actor); }

    @PostMapping("/cases/{id}/generate") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    String generate(@PathVariable UUID id,Principal actor,HttpServletRequest http){ return service.generate(id,actor,http); }

    @PostMapping("/cases/{id}/submit") @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER')")
    String submit(@PathVariable UUID id,@RequestParam long version,Principal actor){ return service.submit(id,version,actor); }

    @GetMapping("/cases/{id}/download") @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS','REVIEWER')")
    ResponseEntity<String> download(@PathVariable UUID id){ return service.download(id); }
}
