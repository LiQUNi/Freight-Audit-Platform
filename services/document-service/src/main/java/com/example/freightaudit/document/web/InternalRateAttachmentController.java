package com.example.freightaudit.document.web;

import com.example.freightaudit.document.domain.RateAttachmentService;
import com.example.freightaudit.document.security.DocumentApiException;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.example.freightaudit.document.security.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 费率附件内部 API（契约 document-intake-and-evidence §9）。上传摘要为原件字节 SHA-256；
 * 摘要批量读取为 `sha256("RATE_ATTACHMENT_IDS\n"+逗号连接的 id)`；读/下载沿用请求路径摘要。
 */
@RestController
@RequestMapping("/internal/documents")
public class InternalRateAttachmentController {
    private final RateAttachmentService attachments;
    private final EnvelopeVerifier verifier;
    public InternalRateAttachmentController(RateAttachmentService attachments,EnvelopeVerifier verifier){
        this.attachments=attachments;this.verifier=verifier;
    }

    @PostMapping(value="/rate-attachments",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String,Object> upload(@RequestParam("file") MultipartFile file,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature) throws Exception {
        if(file==null||file.isEmpty())throw DocumentApiException.validation("上传文件为空");
        byte[] bytes=file.getBytes();
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_EXTRACT",EnvelopeVerifier.sha256(bytes));
        return attachments.upload(tenant,bytes,file.getOriginalFilename());
    }

    @PostMapping(value="/rate-attachments:summaries",consumes=MediaType.APPLICATION_JSON_VALUE)
    public List<Map<String,Object>> summaries(@RequestBody Map<String,Object> body,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature){
        Object raw=body.get("ids");
        if(!(raw instanceof List<?> list))throw DocumentApiException.validation("附件摘要范围无效");
        List<UUID> ids=list.stream().map(value->UUID.fromString(Objects.toString(value,""))).toList();
        String canonical="RATE_ATTACHMENT_IDS\n"+String.join(",",ids.stream().map(UUID::toString).toList());
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_STATUS",
            EnvelopeVerifier.sha256(canonical.getBytes(StandardCharsets.UTF_8)));
        return attachments.summaries(tenant,ids);
    }

    @GetMapping("/rate-attachments/{attachmentId}")
    public Map<String,Object> summary(@PathVariable UUID attachmentId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_STATUS",digest("GET",request));
        return attachments.summary(tenant,attachmentId);
    }

    @GetMapping("/rate-attachments/{attachmentId}/rows")
    public Map<String,Object> rows(@PathVariable UUID attachmentId,@RequestParam(defaultValue="1") int sheet,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="50") int limit,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_STATUS",digest("GET",request));
        return attachments.rows(tenant,attachmentId,sheet,offset,limit);
    }

    @GetMapping("/rate-attachments/{attachmentId}/source")
    public ResponseEntity<StreamingResponseBody> source(@PathVariable UUID attachmentId,
            @RequestHeader(EnvelopeVerifier.HEADER_ENVELOPE) String envelope,
            @RequestHeader(EnvelopeVerifier.HEADER_SIGNATURE) String signature,
            HttpServletRequest request){
        TenantContext tenant=verifier.verify(envelope,signature,"DOCUMENT_DOWNLOAD",digest("GET",request));
        var info=attachments.source(tenant,attachmentId);
        String filename=Objects.toString(info.get("filename"),"rate-attachment.xlsx");
        long size=((Number)info.get("byte_size")).longValue();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(size)
            .header("X-Content-Type-Options","nosniff").header("Content-Disposition",
                "attachment; filename=\"rate-attachment.xlsx\"")
            .cacheControl(CacheControl.noStore())
            .body(output->attachments.copySource(tenant,attachmentId,output));
    }

    private static String digest(String method,HttpServletRequest request){
        String query=request.getQueryString();
        return EnvelopeVerifier.requestDigest(method,request.getRequestURI()
            +(query==null||query.isBlank()?"":"?"+query));
    }
}
