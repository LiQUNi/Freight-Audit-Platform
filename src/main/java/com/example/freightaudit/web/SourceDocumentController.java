package com.example.freightaudit.web;

import com.example.freightaudit.ingestion.SourceDocuments;
import com.example.freightaudit.security.TenantAccess;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/documents")
@PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
public class SourceDocumentController {
    private final SourceDocuments documents;
    private final TenantAccess access;
    public SourceDocumentController(SourceDocuments documents,TenantAccess access){this.documents=documents;this.access=access;}
    @GetMapping public List<SourceDocuments.Document> list(@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="50") int limit){
        return documents.list(access.current(),offset,limit);
    }
    @GetMapping("/{id}/source")
    public ResponseEntity<StreamingResponseBody> source(@PathVariable UUID id) {
        var tenant=access.current();var document=documents.get(tenant,id);
        String filename=document.filename().replaceAll("[\\r\\n\\x00/\\\\]","_");
        if(filename.isBlank()||filename.length()>180)filename="source-"+id;
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(document.byteSize())
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(filename,java.nio.charset.StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore())
            .body(output->documents.copyTo(tenant,id,output));
    }
}
