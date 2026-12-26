package com.example.freightaudit.web;

import com.example.freightaudit.authority.DocumentEventInbox;
import com.example.freightaudit.document.RemoteDeniedException;
import com.example.freightaudit.document.RemoteDocumentClient;
import com.example.freightaudit.document.RemoteReplies;
import com.example.freightaudit.ingestion.SourceDocuments;
import com.example.freightaudit.security.TenantAccess;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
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
    private final RemoteDocumentClient remote;
    private final RemoteReplies replies;
    private final DocumentEventInbox inbox;
    private final boolean remoteEnabled;
    public SourceDocumentController(SourceDocuments documents,TenantAccess access,RemoteDocumentClient remote,
            RemoteReplies replies,DocumentEventInbox inbox,
            @Value("${audit.document.remote-enabled:false}") boolean remoteEnabled){
        this.documents=documents;this.access=access;this.remote=remote;this.replies=replies;this.inbox=inbox;
        this.remoteEnabled=remoteEnabled;
    }
    @GetMapping public List<SourceDocuments.Document> list(@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="50") int limit){
        return documents.list(access.current(),offset,limit);
    }
    /** 旧 URL 由原件 ID 指向 document 候选原件；未交接的 ID 返回真实状态而不是虚构读取。 */
    @GetMapping("/{id}/source")
    public ResponseEntity<StreamingResponseBody> source(@PathVariable UUID id) {
        if(remoteEnabled){
            var tenant=access.current();
            String candidate=inbox.sourceCandidate(tenant.tenant(),id.toString());
            if(candidate==null)throw new RemoteDeniedException(409,"该原件尚未完成交接，暂不可下载");
            return replies.stream(remote.get(tenant,"/internal/documents/candidates/"+candidate+"/original","DOCUMENT_DOWNLOAD"));
        }
        var tenant=access.current();var document=documents.get(tenant,id);
        String filename=document.filename().replaceAll("[\\r\\n\\x00/\\\\]","_");
        if(filename.isBlank()||filename.length()>180)filename="source-"+id;
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(document.byteSize())
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(filename,java.nio.charset.StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore())
            .body(output->documents.copyTo(tenant,id,output));
    }
}
