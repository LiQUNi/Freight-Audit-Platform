package com.example.freightaudit.web;

import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.security.DemoQuota;
import static com.example.freightaudit.Json.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;


import com.example.freightaudit.contract.ContractExtractionApplicationService;
@RestController
public class ContractExtraction {
    private final ContractExtractionApplicationService service;
    private final SourceDocuments documents;
    private final com.example.freightaudit.contract.ContractRepository contracts;
    private final com.example.freightaudit.security.TenantAccess access;
    public ContractExtraction(ContractExtractionApplicationService service,SourceDocuments documents,com.example.freightaudit.security.TenantAccess access,com.example.freightaudit.contract.ContractRepository contracts){
        this.service=service;this.documents=documents;this.access=access;this.contracts=contracts;
    }
    private ContractExtractionApplicationService.ModelRequest modelRequest(HttpServletRequest request){
        return new ContractExtractionApplicationService.ModelRequest(request.getSession().getId(),request.getRemoteAddr());
    }

    @PostMapping("/api/tariffs/extract")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> extract(@RequestParam String text,HttpServletRequest request){ return service.extract(text,modelRequest(request)); }

    @PostMapping(value="/api/tariffs/extract-file",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public Map<String,Object> extractFile(@RequestParam MultipartFile file,HttpServletRequest request) throws Exception{
        if(file.isEmpty()||file.getSize()>2*1024*1024)throw new IllegalArgumentException("合同 PDF 限 2 MB 以内");
        return service.extractFile(file.getBytes(),file.getOriginalFilename(),modelRequest(request));
    }

    @GetMapping("/api/tariffs/candidates/{id}/source")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS')")
    public ResponseEntity<byte[]> source(@PathVariable UUID id){
        var tenant=access.current();
        byte[] bytes=documents.legacyBytes(tenant,documents.forCandidate(tenant,id));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
            .header(HttpHeaders.CONTENT_DISPOSITION,"inline; filename=contract.pdf")
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(bytes);
    }
    @GetMapping("/api/tariffs/candidates/{id}/pages")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> pages(@PathVariable UUID id){return contracts.pages(access.current(),id);}

    @GetMapping("/api/tariffs/candidates/{id}/pages/{page}/image")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','ADMIN','LOGISTICS','REVIEWER')")
    public ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> image(@PathVariable UUID id,@PathVariable int page){
        if(page<1||page>30)throw new IllegalArgumentException("页码范围为1至30");
        var tenant=access.current();
        contracts.requirePage(tenant,id,page);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body(output->contracts.pageImage(tenant,id,page,output));
    }
}
