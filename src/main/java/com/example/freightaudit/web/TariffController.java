package com.example.freightaudit.web;

import static com.example.freightaudit.Json.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;


import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.contract.TariffApplicationService;
import com.example.freightaudit.contract.TariffRateAttachmentService;
import com.example.freightaudit.ingestion.SourceDocuments;
import com.example.freightaudit.security.TenantAccess;
import org.springframework.http.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
@RestController
@RequestMapping("/api/tariffs")
public class TariffController {
    private final TariffApplicationService service;
    private final TariffRateAttachmentService attachments;
    private final SourceDocuments documents;
    private final TenantAccess access;
    public TariffController(TariffApplicationService service,TariffRateAttachmentService attachments,SourceDocuments documents,TenantAccess access){
        this.service=service;this.attachments=attachments;this.documents=documents;this.access=access;
    }

    @GetMapping
    public List<Map<String,Object>> list(){ return service.list(); }

    /** Independent compatible path; the legacy array above keeps its shape and full size. */
    @GetMapping("/search")
    public Map<String,Object> search(@RequestParam(required=false) String carrier,
            @RequestParam(required=false) String contract,@RequestParam(required=false) String status,
            @RequestParam(required=false) String effectiveOn,@RequestParam(required=false) String offset,
            @RequestParam(required=false) String limit){
        return service.search(com.example.freightaudit.contract.ContractSearchQuery.parse(carrier,contract,status,
                effectiveOn,offset,limit));
    }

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

    @PostMapping(value="/{id}/attachments",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> attach(@PathVariable UUID id,@RequestParam("file") MultipartFile file) throws Exception{ return attachments.upload(id,file); }

    @GetMapping("/{id}/attachments")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> attachmentList(@PathVariable UUID id){ return attachments.list(id); }

    @GetMapping("/attachments/{id}/rows")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> rows(@PathVariable UUID id,@RequestParam(defaultValue="1") int sheet,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="50") int limit){
        return attachments.rows(id,sheet,offset,limit);
    }

    @PostMapping("/attachments/{id}/mapping")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> mapping(@PathVariable UUID id,@RequestBody MappingRequest request){
        if(request==null)throw new IllegalArgumentException("请选择单元格与费率字段");
        return attachments.map(id,request.field(),request.sheet(),request.row(),request.col());
    }

    @DeleteMapping("/attachments/{id}/mapping/{field}")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Boolean> clearMapping(@PathVariable UUID id,@PathVariable String field){
        attachments.clear(id,field);return Map.of("ok",true);
    }

    @GetMapping("/attachments/{id}/source")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public ResponseEntity<StreamingResponseBody> source(@PathVariable UUID id){
        var tenant=access.current();
        var document=documents.get(tenant,attachments.sourceDocument(id));
        String filename=document.filename().replaceAll("[\\r\\n\\x00/\\\\]","_");
        if(filename.isBlank()||filename.length()>180)filename="rate-attachment.xlsx";
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(document.byteSize())
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(filename,java.nio.charset.StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore())
            .body(output->documents.copyTo(tenant,document.id(),output));
    }
    public record MappingRequest(String field,int sheet,int row,int col){}
}
